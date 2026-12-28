#!/usr/bin/env python3
"""
png_ascii.py — Leitor de PNG puro (zlib + struct, sem Pillow) que imprime regioes em ASCII.

Util quando o modelo nao tem visao de imagem, quando o OCR falha em fontes pixeladas
do Minecraft (1x/2x) ou quando se quer leitura deterministica de pixels sem alucinacao.

Uso:
  python png_ascii.py imagem.png --info
  python png_ascii.py imagem.png --auto-gui
  python png_ascii.py imagem.png --rect 790,345,1130,380 --mode light
  python png_ascii.py imagem.png --rect 790,415,1130,445 --mode red --step 1
  python png_ascii.py imagem.png --grid --grid-rect 700,250,1200,800 --grid-step 10

Modos de --rect:
  dark   : texto escuro sobre fundo claro (# = pixel com luminosidade < threshold)
  light  : texto claro sobre fundo escuro (# = pixel com luminosidade >= threshold) — tipico de <input> BlockUI
  red    : texto vermelho/erro (# = r > g+30 e r > b+30)
  mixed  : misto (R = vermelho, # = escuro, w = claro, + = meio-tom, . = claro/fundo)

Dica para GUI do Minecraft com guiScale=2: cada pixel logico do jogo vira 2x2 pixels na tela.
Para fontes em escala 2, --step 2 costuma bastar e reduz largura; se sair ilegivel, use --step 1.
"""
import argparse
import struct
import sys
import zlib


class PNGImage:
    def __init__(self, path):
        with open(path, 'rb') as f:
            raw = f.read()
        if raw[:8] != b'\x89PNG\r\n\x1a\n':
            raise ValueError('Nao e um arquivo PNG valido: ' + path)
        pos = 8
        idat = bytearray()
        plte = None
        trns = None
        self.w = self.h = self.bitdepth = self.ctype = 0
        while pos < len(raw):
            length = struct.unpack_from('>I', raw, pos)[0]
            chunk_type = raw[pos + 4:pos + 8]
            chunk = raw[pos + 8:pos + 8 + length]
            pos += 12 + length
            if chunk_type == b'IHDR':
                self.w, self.h, self.bitdepth, self.ctype = struct.unpack('>IIBB', chunk[:10])
            elif chunk_type == b'PLTE':
                plte = [tuple(chunk[i:i + 3]) for i in range(0, len(chunk), 3)]
            elif chunk_type == b'tRNS':
                trns = chunk
            elif chunk_type == b'IDAT':
                idat.extend(chunk)
            elif chunk_type == b'IEND':
                break

        if self.ctype == 3 and plte is None:
            raise ValueError('PNG indexado sem chunk PLTE')
        channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(self.ctype)
        if channels is None:
            raise ValueError('Color type nao suportado: %s' % self.ctype)
        if self.bitdepth not in (1, 2, 4, 8, 16):
            raise ValueError('Bit depth nao suportado: %s' % self.bitdepth)

        bits_per_pixel = channels * self.bitdepth
        bpp = max(1, bits_per_pixel // 8)  # bytes por pixel p/ filtro (para <8 bits e 1 byte)
        stride = (self.w * bits_per_pixel + 7) // 8
        dec = zlib.decompress(bytes(idat))
        expected_min = (stride + 1) * self.h
        if len(dec) < expected_min:
            raise ValueError('Dados IDAT descomprimidos menores que o esperado')

        rows = []
        prev = bytearray(stride)
        i = 0
        for _ in range(self.h):
            ftype = dec[i]
            i += 1
            line = bytearray(dec[i:i + stride])
            i += stride
            if ftype == 1:
                for x in range(bpp, stride):
                    line[x] = (line[x] + line[x - bpp]) & 0xff
            elif ftype == 2:
                for x in range(stride):
                    line[x] = (line[x] + prev[x]) & 0xff
            elif ftype == 3:
                for x in range(stride):
                    a = line[x - bpp] if x >= bpp else 0
                    line[x] = (line[x] + ((a + prev[x]) >> 1)) & 0xff
            elif ftype == 4:
                for x in range(stride):
                    a = line[x - bpp] if x >= bpp else 0
                    b = prev[x]
                    c = prev[x - bpp] if x >= bpp else 0
                    p = a + b - c
                    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                    pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                    line[x] = (line[x] + pr) & 0xff
            elif ftype != 0:
                raise ValueError('Filtro PNG desconhecido: %s' % ftype)
            rows.append(line)
            prev = line

        self._rows = rows
        self._channels = channels
        self._bpp = bpp
        self._plte = plte
        self._trns = trns

    def px(self, x, y):
        """Retorna (r, g, b) em 0..255 para coordenada (x, y) em pixels da imagem."""
        if x < 0 or y < 0 or x >= self.w or y >= self.h:
            return (0, 0, 0)
        line = self._rows[y]
        bd, ct = self.bitdepth, self.ctype
        if ct in (0, 4):
            if bd == 8:
                v = line[x]
            elif bd == 16:
                v = line[x * 2]
            else:
                per_byte = 8 // bd
                byte = line[x // per_byte]
                shift = 8 - bd - (x % per_byte) * bd
                v = ((byte >> shift) & ((1 << bd) - 1)) * 255 // ((1 << bd) - 1)
            return (v, v, v)
        if ct == 3:
            per_byte = 8 // bd
            byte = line[x // per_byte]
            shift = 8 - bd - (x % per_byte) * bd
            idx = (byte >> shift) & ((1 << bd) - 1)
            return self._plte[idx] if idx < len(self._plte) else (0, 0, 0)
        o = x * self._bpp
        if bd == 16:
            return (line[o], line[o + 2], line[o + 4])
        return (line[o], line[o + 1], line[o + 2])


def char_for(rgb, mode, threshold):
    r, g, b = rgb
    lum = (r + g + b) / 3.0
    is_red = r > g + 30 and r > b + 30
    if mode == 'dark':
        return '#' if lum < threshold else '.'
    if mode == 'light':
        return '#' if lum >= threshold else '.'
    if mode == 'red':
        return '#' if is_red else '.'
    # mixed
    if is_red and r > 110:
        return 'R'
    if lum < 80:
        return '#'
    if lum < threshold + 30:
        return '+'
    if lum > 215:
        return ' '
    return '.'


def parse_rect(s):
    parts = [int(v.strip()) for v in s.split(',')]
    if len(parts) != 4:
        raise argparse.ArgumentTypeError('Rect deve ser x0,y0,x1,y1')
    x0, y0, x1, y1 = parts
    if x1 <= x0 or y1 <= y0:
        raise argparse.ArgumentTypeError('Rect precisa ter x1>x0 e y1>y0')
    return x0, y0, x1, y1


def parse_pair(s):
    parts = [int(v.strip()) for v in s.split(',')]
    if len(parts) != 2:
        raise argparse.ArgumentTypeError('Par deve ser x,z (ou x,y)')
    return parts[0], parts[1]


def print_grid(img, rect, step):
    x0, y0, x1, y1 = rect
    print('GRID rect=%s step=%s (colunas: dezenas/centenas de x; linhas: y)' % (rect, step))
    # ruler de centenas
    header1 = '      '
    header2 = '      '
    xs = list(range(x0, x1, step))
    for x in xs:
        header1 += str((x // 100) % 10)
        header2 += str((x // 10) % 10)
    print(header1)
    print(header2)
    for y in range(y0, y1, step):
        row = []
        for x in xs:
            r, g, b = img.px(x, y)
            if r > 180 and g > 165 and b > 125 and r >= b + 25:
                ch = '.'   # pergaminho / papel
            elif r > 235 and g > 235 and b > 235:
                ch = 'w'   # branco (fundo de input/campo claro)
            elif r < 45 and g < 45 and b < 45:
                ch = '#'   # preto / fundo escuro
            elif r > g + 40 and r > b + 40:
                ch = 'R'   # vermelho
            elif (r + g + b) / 3 < 110:
                ch = 'd'   # escuro medio
            else:
                ch = ' '
            row.append(ch)
        print('%5d %s' % (y, ''.join(row)))


def find_parchment_bbox(img):
    """Maior componente conexo de celulas 16x16 com maioria de pixels tipo pergaminho.
    Evita que blocos de areia/madeira espalhados no cenario estiquem o bounding box global."""
    cell = 16
    gw = img.w // cell
    gh = img.h // cell
    good = [[False] * gw for _ in range(gh)]
    for gy in range(gh):
        for gx in range(gw):
            hits = 0
            total = 0
            for dy in range(0, cell, 4):
                for dx in range(0, cell, 4):
                    r, g, b = img.px(gx * cell + dx, gy * cell + dy)
                    total += 1
                    if r > 180 and g > 165 and b > 125 and r >= b + 25:
                        hits += 1
            if hits * 2 >= total:
                good[gy][gx] = True
    visited = [[False] * gw for _ in range(gh)]
    best = None
    for sy in range(gh):
        for sx in range(gw):
            if not good[sy][sx] or visited[sy][sx]:
                continue
            stack = [(sx, sy)]
            visited[sy][sx] = True
            cells = []
            while stack:
                cx, cy = stack.pop()
                cells.append((cx, cy))
                for nx, ny in ((cx - 1, cy), (cx + 1, cy), (cx, cy - 1), (cx, cy + 1)):
                    if 0 <= nx < gw and 0 <= ny < gh and good[ny][nx] and not visited[ny][nx]:
                        visited[ny][nx] = True
                        stack.append((nx, ny))
            if len(cells) < 40:
                continue
            xs = [c[0] for c in cells]
            ys = [c[1] for c in cells]
            min_x, max_x = min(xs) * cell, (max(xs) + 1) * cell
            min_y, max_y = min(ys) * cell, (max(ys) + 1) * cell
            # Rejeita telas quase inteiras (menu de fundo / falso positivo)
            if (max_x - min_x) * (max_y - min_y) > img.w * img.h * 0.85:
                continue
            if best is None or len(cells) > best[0]:
                best = (len(cells), (max(0, min_x - 8), max(0, min_y - 8),
                                     min(img.w, max_x + 8), min(img.h, max_y + 8)))
    return best[1] if best else None


def main():
    p = argparse.ArgumentParser(description='Le PNG sem Pillow e imprime ASCII deterministico.')
    p.add_argument('image', help='Caminho do arquivo .png')
    p.add_argument('--info', action='store_true', help='Mostra largura, altura, bit depth e color type')
    p.add_argument('--auto-gui', action='store_true', help='Sugere retangulo da janela de papel/pergaminho detectada')
    p.add_argument('--grid', action='store_true', help='Imprime mapa grosseiro de cores (localizar janelas/botoes)')
    p.add_argument('--grid-rect', type=parse_rect, default=None, help='Area do --grid (x0,y0,x1,y1)')
    p.add_argument('--grid-step', type=int, default=10, help='Passo do --grid (default 10 px)')
    p.add_argument('--rect', type=parse_rect, action='append', default=[], help='Regiao x0,y0,x1,y1 (pode repetir)')
    p.add_argument('--mode', choices=['dark', 'light', 'red', 'mixed'], default='dark', help='Filtro ASCII (default dark)')
    p.add_argument('--step', type=int, default=1, help='Passo em pixels X e Y dentro de --rect (default 1; 2 para guiScale 2)')
    p.add_argument('--threshold', type=int, default=140, help='Limiar de luminosidade 0..255 (default 140)')
    args = p.parse_args()

    img = PNGImage(args.image)
    if args.info or (not args.grid and not args.rect and not args.auto_gui):
        print('PNG %dx%d bitdepth=%d ctype=%d' % (img.w, img.h, img.bitdepth, img.ctype))
    if args.auto_gui:
        bb = find_parchment_bbox(img)
        if bb:
            print('Sugestao de janela pergaminho: --rect %d,%d,%d,%d' % bb)
        else:
            print('Nenhuma area ampla de pergaminho detectada; use --grid para localizar manualmente.')
    if args.grid:
        rect = args.grid_rect or (0, 0, min(img.w, 1920), min(img.h, 1080))
        print_grid(img, rect, args.grid_step)
    for idx, (x0, y0, x1, y1) in enumerate(args.rect):
        x0, y0 = max(0, x0), max(0, y0)
        x1, y1 = min(img.w, x1), min(img.h, y1)
        print('=== rect[%d] [%d,%d .. %d,%d] mode=%s step=%d ===' % (idx, x0, y0, x1, y1, args.mode, args.step))
        for y in range(y0, y1, args.step):
            row = []
            for x in range(x0, x1, args.step):
                # amostra media simples no bloco step x step para nao perder tracos finos
                rgb = img.px(x, y)
                row.append(char_for(rgb, args.mode, args.threshold))
            print(''.join(row))


if __name__ == '__main__':
    main()
