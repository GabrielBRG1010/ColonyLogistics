#!/usr/bin/env python3
"""
nbt_dump.py — Leitor NBT (.dat) e region (.mca) em Python puro (READ-ONLY, nunca grava).

Permite auditoria forense de SavedData de mods e MineColonies com o jogo fechado ou aberto
(sem editar .dat a mao — curas devem ser sempre por codigo/reconciliacao idempotente).

Exemplos (.dat):
  python nbt_dump.py deliveries.dat --keys
  python nbt_dump.py colonylogistics_deliveries.dat --path manifests --limit 5
  python nbt_dump.py colony1.dat --path buildingManager.buildings --where type=minecolonies:warehouse --limit 0
  python nbt_dump.py colony1.dat --no-unwrap --keys     # mostra envelope cru sem 'data'

Exemplos (.mca — region files do Overworld ficam em <mundo>/region/, Nether em DIM-1/region):
  python nbt_dump.py r.-15.-3.mca --near -7400,-1420 --radius 3 --be-filter rack --stacks
  python nbt_dump.py r.-15.-3.mca --near -7400,-1420 --radius 1 --be-filter warehouse

Regras importantes incorporadas:
  - Envelope: alguns SavedData tem raiz {'data': {...}}, outros nao. Por padrao usamos
    root['data'] se for dict, senao root (desligue com --no-unwrap). Nunca ['data'] fixo.
  - Contadores NBT: byte signed (type 1) e convertido para int com sinal corretamente.
  - Compressao: tenta gzip, depois zlib, depois raw (alguns saves usam raw/zlib).
"""
import argparse
import gzip
import json
import os
import struct
import sys
import zlib


class NBTReader:
    def __init__(self, data):
        self.data = data
        self.pos = 0

    def _take(self, n):
        if self.pos + n > len(self.data):
            raise ValueError('NBT truncado na posicao %d (queria %d bytes)' % (self.pos, n))
        b = self.data[self.pos:self.pos + n]
        self.pos += n
        return b

    def _unpack(self, fmt):
        size = struct.calcsize(fmt)
        vals = struct.unpack(fmt, self._take(size))
        return vals[0]

    def string(self):
        n = self._unpack('>H')
        raw = self._take(n)
        try:
            return raw.decode('utf-8')
        except UnicodeDecodeError:
            # NBT usa modified UTF-8 em strings raras; fallback seguro
            return raw.decode('utf-8', errors='replace')

    def payload(self, tag):
        if tag == 1:
            return self._unpack('>b')
        if tag == 2:
            return self._unpack('>h')
        if tag == 3:
            return self._unpack('>i')
        if tag == 4:
            return self._unpack('>q')
        if tag == 5:
            return self._unpack('>f')
        if tag == 6:
            return self._unpack('>d')
        if tag == 7:
            n = self._unpack('>i')
            return list(self._take(n))
        if tag == 8:
            return self.string()
        if tag == 9:
            et = self._unpack('>b')
            n = self._unpack('>i')
            if n < 0:
                # Java permite tamanho negativo em listas vazias corrompidas/legadas -> trata como vazia
                return []
            return [self.payload(et) for _ in range(n)]
        if tag == 10:
            d = {}
            while True:
                t = self._unpack('>b')
                if t == 0:
                    break
                name = self.string()
                d[name] = self.payload(t)
            return d
        if tag == 11:
            n = self._unpack('>i')
            return [self._unpack('>i') for _ in range(n)]
        if tag == 12:
            n = self._unpack('>i')
            return [self._unpack('>q') for _ in range(n)]
        raise ValueError('Tag NBT desconhecida: %s na pos %d' % (tag, self.pos))


def parse_nbt_bytes(data):
    """Retorna (root_name, root_dict)."""
    last_err = None
    for decompress in (gzip.decompress, zlib.decompress, lambda b: b):
        try:
            raw = decompress(data)
            r = NBTReader(raw)
            t = r._unpack('>b')
            if t != 10:
                raise ValueError('Root tag nao e Compound (tag=%d)' % t)
            name = r.string()
            root = r.payload(t)
            return name, root
        except Exception as e:
            last_err = e
    raise ValueError('Falha ao ler NBT: %s' % last_err)


def parse_nbt_file(path):
    with open(path, 'rb') as f:
        return parse_nbt_bytes(f.read())


def parse_region_chunk(buf, idx):
    off = (buf[idx] << 16) | (buf[idx + 1] << 8) | buf[idx + 2]
    sectors = buf[idx + 3]
    if off == 0 or sectors == 0:
        return None
    start = off * 4096
    if start + 5 > len(buf):
        return None
    length = struct.unpack_from('>I', buf, start)[0]
    comp_type = buf[start + 4]
    comp = buf[start + 5:start + 4 + length]
    try:
        if comp_type == 1:
            raw = gzip.decompress(comp)
        elif comp_type == 2:
            raw = zlib.decompress(comp)
        elif comp_type == 3:
            raw = comp
        else:
            raw = zlib.decompress(comp)
    except Exception:
        raw = zlib.decompress(comp)
    r = NBTReader(raw)
    t = r._unpack('>b')
    name = r.string()
    return r.payload(t)


def read_region_chunks(path):
    with open(path, 'rb') as f:
        buf = f.read()
    if len(buf) < 8192:
        return []
    base = os.path.basename(path)
    # r.<rx>.<rz>.mca
    parts = base[:-4].split('.')
    rx, rz = int(parts[1]), int(parts[2])
    out = []
    for cz_local in range(32):
        for cx_local in range(32):
            idx = (cx_local + cz_local * 32) * 4
            ch = parse_region_chunk(buf, idx)
            if ch is not None:
                cx = ch.get('xPos', rx * 32 + cx_local)
                cz = ch.get('zPos', rz * 32 + cz_local)
                out.append((cx, cz, ch))
    return out


def find_stacks(node, acc):
    """Soma item stacks vanilla-like {'id': 'namespace:item', 'Count': n} em qualquer profundidade."""
    if isinstance(node, dict):
        i = node.get('id')
        c = node.get('Count')
        if isinstance(i, str) and isinstance(c, (int, float)) and ':' in i and c > 0:
            acc[i] = acc.get(i, 0) + int(c)
        for v in node.values():
            find_stacks(v, acc)
    elif isinstance(node, list):
        for v in node:
            find_stacks(v, acc)


def to_jsonable(obj, limit, depth=0):
    """limit aplica-se apenas ao tamanho de LISTAS; chaves de dict nunca sao cortadas."""
    if depth > 40:
        return '...'
    if isinstance(obj, dict):
        return {str(k): to_jsonable(v, limit, depth + 1) for k, v in obj.items()}
    if isinstance(obj, list):
        out = [to_jsonable(v, limit, depth + 1) for v in (obj if limit <= 0 else obj[:limit])]
        if limit > 0 and len(obj) > limit:
            out.append('... (%d itens omitidos de %d)' % (len(obj) - limit, len(obj)))
        return out
    if isinstance(obj, str) and len(obj) > 400:
        return obj[:400] + '... (%d chars)' % len(obj)
    return obj


def describe(obj):
    if isinstance(obj, dict):
        return 'Compound(%d chaves: %s)' % (len(obj), ', '.join(list(obj.keys())[:25]))
    if isinstance(obj, list):
        return 'List(len=%d)' % len(obj)
    s = repr(obj)
    return s if len(s) < 120 else s[:120] + '...'


def get_path(obj, path):
    if not path:
        return obj
    cur = obj
    for raw_tok in path.replace('[', '.').replace(']', '').split('.'):
        if raw_tok == '':
            continue
        if isinstance(cur, list):
            idx = int(raw_tok)
            cur = cur[idx]
        elif isinstance(cur, dict):
            if raw_tok not in cur:
                raise KeyError('Chave "%s" nao encontrada em dict com chaves: %s' % (raw_tok, list(cur.keys())[:30]))
            cur = cur[raw_tok]
        else:
            raise ValueError('Caminho para em "%s" (valor nao navegavel: %s)' % (raw_tok, type(cur).__name__))
    return cur


def main():
    p = argparse.ArgumentParser(description='Leitor NBT .dat e .mca read-only (sem dependencias externas).')
    p.add_argument('file', help='Arquivo .dat NBT ou region .mca')
    p.add_argument('--no-unwrap', action='store_true', help='Nao usar root["data"] automaticamente')
    p.add_argument('--keys', action='store_true', help='Lista chaves do nivel selecionado com descricao')
    p.add_argument('--path', default='', help='Caminho com pontos (ex: buildingManager.buildings.0). Indices de lista funcionam.')
    p.add_argument('--where', default=None, help='Filtrar lista de dicts por chave=valor (ex: type=minecolonies:warehouse)')
    p.add_argument('--limit', type=int, default=30, help='Max itens por lista no output JSON (0 = ilimitado; default 30)')
    p.add_argument('--full', action='store_true', help='Imprime JSON completo do valor selecionado (respeita --limit)')
    # .mca
    p.add_argument('--near', nargs='+', default=None, metavar='X',
                   help='Coordenadas de bloco para centrar busca em chunks (.mca): use --near X Z ou --near=X,Z')
    p.add_argument('--radius', type=int, default=3, help='Raio em chunks ao redor de --near (default 3)')
    p.add_argument('--be-filter', default='', help='Substring no id da block entity (ex: rack, warehouse). Vazio = todas')
    p.add_argument('--stacks', action='store_true', help='Agrega e soma itens {id, Count} nas block entities encontradas')
    args = p.parse_args()

    if args.file.lower().endswith('.mca'):
        if not args.near:
            print('Para .mca informe --near X Z (ex: --near -7400 -1420)', file=sys.stderr)
            sys.exit(2)
        raw_near = ','.join(args.near).split(',')
        if len(raw_near) != 2:
            print('Formato invalido de --near; use --near X Z', file=sys.stderr)
            sys.exit(2)
        bx, bz = int(raw_near[0]), int(raw_near[1])
        ccx, ccz = bx >> 4, bz >> 4
        chunks = read_region_chunks(args.file)
        cmap = {(cx, cz): ch for cx, cz, ch in chunks}
        be_items_total = {}
        be_shown = 0
        for dz in range(-args.radius, args.radius + 1):
            for dx in range(-args.radius, args.radius + 1):
                ch = cmap.get((ccx + dx, ccz + dz))
                if ch is None:
                    continue
                bes = ch.get('block_entities') or ch.get('TileEntities') or []
                for be in bes:
                    bid = str(be.get('id', ''))
                    if args.be_filter and args.be_filter.lower() not in bid.lower():
                        continue
                    be_shown += 1
                    if args.stacks:
                        find_stacks(be, be_items_total)
                    elif args.limit == 0 or be_shown <= args.limit:
                        print('BE (%s, %s, %s) id=%s keys=%s' % (
                            be.get('x'), be.get('y'), be.get('z'), bid,
                            ','.join(be.keys())))
        print('Chunks carregados do arquivo: %d | Block entities correspondentes: %d' % (len(chunks), be_shown))
        if args.stacks:
            print('=== Totais de itens encontrados ===')
            for k, v in sorted(be_items_total.items(), key=lambda kv: (-kv[1], kv[0])):
                print('  %s : %d' % (k, v))
        return

    name, root = parse_nbt_file(args.file)
    if args.no_unwrap:
        data = root
    else:
        data = root.get('data', root) if isinstance(root, dict) else root

    try:
        val = get_path(data, args.path)
    except Exception as e:
        print('Erro no --path "%s": %s' % (args.path, e), file=sys.stderr)
        print('Chaves disponiveis no nivel inicial: %s' % (list(data.keys()) if isinstance(data, dict) else type(data).__name__), file=sys.stderr)
        sys.exit(1)

    if args.where:
        if not isinstance(val, list):
            print('--where exige que o valor selecionado seja uma lista', file=sys.stderr)
            sys.exit(1)
        if '=' not in args.where:
            print('--where deve ser chave=valor', file=sys.stderr)
            sys.exit(1)
        k, v = args.where.split('=', 1)
        val = [item for item in val if isinstance(item, dict) and str(item.get(k)) == v]

    if args.keys or (args.path == '' and not args.where):
        target = data if args.path == '' else val
        print('Root tag name=%r | usando %s' % (name, 'root["data"]' if (not args.no_unwrap and isinstance(root, dict) and 'data' in root) else 'root'))
        if isinstance(target, dict):
            for k, v in target.items():
                print('  %-32s %s' % (k, describe(v)))
        else:
            print(describe(target))
        if args.full:
            print('---')
            print(json.dumps(to_jsonable(target, args.limit), ensure_ascii=False, indent=2))
    else:
        print(json.dumps(to_jsonable(val, args.limit), ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
