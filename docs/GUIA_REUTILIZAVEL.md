# Guia Reutilizável — Mods Minecraft Forge 1.20.1, Integrações, GUI e Diagnóstico Forense

> **Origem**: consolidado de toda a sessão de desenvolvimento e depuração do mod *Colony Logistics* (add-on de MineColonies, versões `0.1.0` → `0.1.2`), em 28/12/2026.
> **Objetivo**: servir de manual portátil para **outros projetos** — não depende deste repositório. Tudo aqui foi verificado em log, bytecode (`javap`), arquivos NBT ou build real; onde algo é específico de MineColonies/BlockUI está marcado **[MineColonies]** / **[BlockUI]**, e onde é geral para Forge 1.20.1 está marcado **[Forge]**.
> **Como usar**:
> 1. Copie este `.md` + `GUIA_MINECOLONIES_MODDING.md` (capítulo abrangente de modding MineColonies) + `png_ascii.py` + `nbt_dump.py` para a pasta `docs/` do próximo projeto.
> 2. No início de uma conversa nova com uma IA, cole o trecho «Prompt de arranque» da §12 e aponte para este guia (e para `GUIA_MINECOLONIES_MODDING.md` quando o projeto for add-on de MineColonies).
> 3. Antes de cada alteração, siga o «Checklist de fatia» da §12.

---

## Índice

- [0. Regras de ouro (resumo de 1 página)](#0-regras-de-ouro-resumo-de-1-página)
- [1. Build, versões e Gradle (Forge 1.20.1)](#1-build-versões-e-gradle-forge-1201)
- [2. Recursos, `pack.mcmeta`, BlockUI e idiomas](#2-recursos-packmcmeta-blockui-e-idiomas)
- [3. Integração MineColonies: APIs verificadas e armadilhas de bytecode](#3-integração-minecolonies-apis-verificadas-e-armadilhas-de-bytecode) → capítulo completo: [`GUIA_MINECOLONIES_MODDING.md`](GUIA_MINECOLONIES_MODDING.md)
- [4. Persistência, write-ahead e crash-safety (revisão A3)](#4-persistência-write-ahead-e-crash-safety-revisão-a3)
- [5. Máquina de estados, histórico e UX de GUI](#5-máquina-de-estados-histórico-e-ux-de-gui)
- [6. Rede, threading e client-side safety](#6-rede-threading-e-client-side-safety)
- [7. Domínio puro e testes JUnit sem Minecraft](#7-domínio-puro-e-testes-junit-sem-minecraft)
- [8. Diagnóstico forense: ground truth antes de adivinhar](#8-diagnóstico-forense-ground-truth-antes-de-adivinhar)
- [9. PowerShell 5.1 e Python no Windows: armadilhas reais](#9-powershell-51-e-python-no-windows-armadilhas-reais)
- [10. Ferramentas incluídas neste pacote](#10-ferramentas-incluídas-neste-pacote)
- [11. Caso real de estudo: a fatia `0.1.2` (como o diagnóstico foi feito)](#11-caso-real-de-estudo-a-fatia-012-como-o-diagnóstico-foi-feito)
- [12. Checklists, prompt de arranque e modelo de `AGENTS.md`](#12-checklists-prompt-de-arranque-e-modelo-de-agentsmd)

---

## 0. Regras de ouro (resumo de 1 página)

1. **Nunca inventar assinatura de API de terceiros.** Verificar primeiro com `javap -p` / `javap -c -p` no **JAR deobfuscado exato** da versão fixada, e registar o contrato em `API_CONTRACT.md`. Se não der para verificar, PARAR e pedir referência — não «tentar compilar e ver».
2. **Nunca modificar, descompilar e reempacotar o `.jar` original** de MineColonies/Structurize/BlockUI/etc. Integrar só pela API pública e por字节码 verificado.
3. **Nunca editar `.dat` de save à mão.** Curas de mundos existentes fazem-se por **código de reconciliação idempotente** no boot/tick (com backfill), preservando conservação de itens.
4. **Um único serviço transacional move itens** (`CargoLedger` / `transact`). Nenhuma GUI, comando ou handler de rede acessa inventário diretamente.
5. **Write-ahead durável ANTES de qualquer mutação física** e por **dimensão**, nunca numa pasta partilhada entre dimensões.
6. **Ordem de commit/rollback**: atualizar mapas → `writeAhead = null` **antes** de `flushMain()` → apagar arquivo WA por último.
7. **`catch` de transação nunca reinsere itens.** A mutação física é auto-reversível e o rollback restaura o escrow; reinserir cria duplicação.
8. **Custódia `WITH_COURIER` ⇒ carga em escrow durável no `SavedData`; qualquer outra custódia ⇒ escrow vazio.** Itens de missão nunca no `InventoryCitizen`.
9. **Chunk descarregado = `UNKNOWN`, nunca «vazio».** Nunca comparar carga de manifesto contra estoque total de inventário partilhado.
10. **Tickets de chunk, se usados, são temporários e sempre libertados.**
11. **`domain.*` é puro Java**: zero imports `net.minecraft.*`, `net.minecraftforge.*` ou `com.minecolonies.*`. Toda a lógica testável por JUnit vive aí.
12. **Pathfinding nativo**: usar `IMinecoloniesNavigator.setPathJob` + `PathJob*` do MineColonies; nunca substituir o motor de pathfinding.
13. **`pack.mcmeta` na raiz do JAR** é obrigatório em Forge 1.20.1, senão XML/PNG/lang do mod ficam invisíveis.
14. **Prefixo `gui/` obrigatório** em `ResourceLocation` de XML do BlockUI.
15. **Sempre ler o log completo e o NBT antes de pedir correção**; nunca corrigir a partir de suposição nem de OCR duvidoso.
16. **Bump de `mod_version` em cada entrega do mod** (e atualizar testes com versão hardcoded), `clean build`, instalar JAR substituindo o anterior, `git commit` + `git push origin main`, `git status` limpo.

---

## 1. Build, versões e Gradle (Forge 1.20.1)

### 1.1 Alvo fixo e armadilha ForgeGradle 7 vs Gradle 8.8
Stack verificado nesta sessão:

| Item | Versão fixa |
|---|---|
| Minecraft | `1.20.1` |
| Forge | `1.20.1-47.4.32` (`loaderVersion [47,)`) |
| JDK | `17` (`java.toolchain.languageVersion = JavaLanguageVersion.of(17)`) |
| Gradle wrapper | `8.8` |
| Mapeamentos | `official 1.20.1` |
| ForgeGradle | `6.0.36` (buildscript classpath) + `fg.deobf(...)` |

**Erro real encontrado**: `ForgeGradle [7.0.29,8.0)` com wrapper `8.8` resolvia para uma versão mais nova que exige Gradle 9.3.0 (`ERROR: ForgeGradle 7 requires Gradle 9.3.0 or later to run`). Fixar `7.0.29` explicitamente **também** impunha esse requisito neste ambiente.

**Solução comprovada** — no `build.gradle`:
```groovy
buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net' }
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '6.0.36', changing: true
    }
}

plugins { id 'java'; id 'idea'; id 'eclipse'; id 'maven-publish' }
apply plugin: 'net.minecraftforge.gradle'

version = project.mod_version
group = 'com.pontozerus'
base.archivesName = project.mod_id
java.toolchain.languageVersion = JavaLanguageVersion.of(17)

minecraft {
    mappings channel: project.mapping_channel, version: project.mapping_version
    runs {
        client {
            workingDirectory project.file('run')
            property 'forge.logging.markers', 'REGISTRIES'
            property 'forge.logging.console.level', 'debug'
            mods { "${project.mod_id}" { source sourceSets.main } }
        }
        server {
            workingDirectory project.file('run')
            args '--nogui'
            mods { "${project.mod_id}" { source sourceSets.main } }
        }
    }
}

dependencies {
    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"
    implementation fg.deobf("com.ldtteam:minecolonies:${minecolonies_version}")
    // idem para structurize, blockui, domum, multipiston, towntalk...
}
```
- **Usar `fg.deobf(...)`** nas dependências LDTTeam e **remover** `net.minecraftforge.renamer` (não é necessário no FG 6).
- **DSL de `runs`**: `configureEach { workingDir = ... }` gera `groovy.lang.MissingPropertyException: workingDir` (`MinecraftExtension.propertyMissing`). Usar `workingDirectory project.file('run')` **dentro** de cada bloco `client`/`server`.
- **Gerar o wrapper quando o buildscript está quebrado**: `gradle wrapper` falha na fase de configuração antes de criar os arquivos. Solução: criar `settings.gradle` mínimo numa pasta temporária, rodar `gradle wrapper --gradle-version 8.8` lá e copiar `gradlew`, `gradlew.bat`, `gradle/wrapper/*` para a raiz do projeto.

### 1.2 Fonte única de versão e `mods.toml`
- `gradle.properties`: `mod_version=0.1.2`, `mod_id=colonylogistics`, etc.
- `build.gradle`: `version = project.mod_version` controla o **nome do JAR** (`archivesName-version.jar`), e `processResources` faz `expand` de `${mod_version}` em `META-INF/mods.toml` (controla a **versão interna** e `Implementation-Version` no `MANIFEST.MF`).
- **Toda dependência obrigatória deve ter a mesma versão em `build.gradle` e `mods.toml`** (com `versionRange`, `mandatory=true`, `ordering="BEFORE"`).
- **Bump obrigatório a cada entrega do mod**: incrementar `mod_version` (`0.1.2` → `0.1.3`) sem alterar versões fixas de MC/Forge/dependências; `clean build` limpa `build/libs` do JAR antigo; **atualizar testes que tenham a versão hardcoded** (neste projeto: `PackMetadataResourceTest` com `version="0.1.2"`). Avisos `[removal]` de `FMLJavaModLoadingContext.get()` / `ModLoadingContext.get()` no Forge 1.20.1 não bloqueiam o build.

### 1.3 Comandos de validação
```powershell
.\gradlew.bat clean build --console=plain   # build completo (compila + reobfusca + testes)
.\gradlew.bat test --info                   # apenas testes puros
.\gradlew.bat dependencies --configuration compileClasspath  # diagnosticar resolucao FG
```
**Ler sempre o resultado real dos testes** em `build/test-results/test/TEST-*.xml` (atributos `tests`, `failures`, `errors`, `skipped`) e `build/reports/tests/test/index.html` — não confiar só em `BUILD SUCCESSFUL`, porque o Gradle pode reutilizar cache. Conferir dentro do JAR final: `pack.mcmeta` na raiz e `version="X"` em `META-INF/mods.toml`.

---

## 2. Recursos, `pack.mcmeta`, BlockUI e idiomas

### 2.1 O crash silencioso do `pack.mcmeta` (lição mais cara da sessão)
**Sintoma**: ao abrir a aba da Warehouse, crash `Gui at "colonylogistics:gui/layouthuts/layoutwarehouselogistics.xml" was not found!` + `FileNotFoundException` do PNG do ícone — **mesmo com o XML e o PNG dentro do JAR**. No `latest.log`: `Missing metadata in pack mod:colonylogistics` e `Missing data pack mod:colonylogistics`.

**Causa raiz (confirmada em `javap` de `net.minecraft.server.packs.repository.Pack.readPackInfo`)**: sem `pack.mcmeta` na raiz do JAR, `getMetadataSection(PackMetadataSection.TYPE)` retorna `null` → `ClientModLoader.clientPackFinder` e `net.minecraftforge.resource.ResourcePackLoader` **não adicionam o pack do mod** em `mod_resources` → o `ReloadableResourceManager` nunca vê os recursos do mod → `Loader.prepare` não indexa o XML.

**Solução**: criar `src/main/resources/pack.mcmeta`:
```json
{
  "pack": {
    "pack_format": 15,
    "description": "Colony Logistics resources"
  }
}
```
`readPackInfo` lê `pack_format` só como inteiro (15 é válido para `CLIENT_RESOURCES` e `SERVER_DATA` em 1.20.1). O `processResources` copia `pack.mcmeta` intacto (só `META-INF/mods.toml` passa por `expand`).

**Prevenção**: teste JUnit puro que lê o classpath (`build/resources/main`) e valida: `/pack.mcmeta` com `pack_format` 15, XML presente, PNG presente, **todas** as chaves `$(...)` do XML existem nos `.json` de lang, UTF-8 válido sem BOM, `version="X.Y.Z"` no `META-INF/mods.toml`. Atualizar esse teste sempre que mudar IDs do XML ou a versão.

### 2.2 [BlockUI] O prefixo `gui/` é obrigatório na `ResourceLocation`
`com.ldtteam.blockui.Loader.prepare` chama `resourceManager.listResources("gui", rl -> rl.getPath().endsWith(".xml"))` e guarda `PaneParams` num mapa cuja chave é o `ResourceLocation` **retornado pelo `listResources`** (com `getPath()` começando por `gui/`).

| Arquivo físico | `LAYOUT` correto | `LAYOUT` errado |
|---|---|---|
| `assets/<modid>/gui/layouthuts/layoutfoo.xml` | `ResourceLocation.tryBuild("<modid>", "gui/layouthuts/layoutfoo.xml")` | `"layouthuts/layoutfoo.xml"` (não bate no cache) |

Conferido também nas janelas nativas: `WindowHutMinPlaceholder` usa literalmente `"gui/layouthuts/layouthutpageactionsmin.xml"`.

### 2.3 [BlockUI] Tags e texturas confirmadas (1.0.193 / MineColonies 1.1.1318)
- Tags: `<image source="...">`, `<text label="$(...)">`, `<input id maxlength="...">`, `<button id source label color>`, `<list emptytext emptycolor="black">` com template `<box size="100% 17" linewidth="1">`.
- Texturas reais do MineColonies: `minecolonies:textures/gui/builderhut/builder_paper.png`, `builder_button_medium.png`, `builder_button_very_small.png`, `minecolonies:textures/gui/button_x.png`.
- `AbstractWindowSkeleton` sem `pages` no XML é seguro (`switchView == null`).
- **Regra de encoding**: todo JSON/XML/lang/Java em **UTF-8 sem BOM**. No PowerShell 5.1 ler com `-Encoding UTF8` e gravar com `[System.IO.File]::WriteAllText($p, $s, [System.Text.UTF8Encoding]::new($false))`.

### 2.4 [MineColonies] Injetar uma aba nativa na Warehouse (`ModuleProducer`)
Checklist verificado por bytecode:
1. `WarehouseLogisticsRegistry.register()` roda em `FMLCommonSetupEvent` via **`event.enqueueWork(...)`** (thread principal — `ModuleProducer.ALL_MODULES` é `HashMap`, não thread-safe).
2. **Ordem determinística de `runtimeID`**: `ModuleProducer` atribui `id = ++runtimeIdGenerator` no construtor e regista-se em `ALL_MODULES`. Antes de `ModBuildings.wareHouse.get().getModuleProducers().add(producer)`, **tocar `BuildingModules.WAREHOUSE_OPTIONS`** para forçar `<clinit>` dos módulos nativos na mesma ordem em cliente e servidor. Tornar o registro idempotente por `producer.key`.
3. **Warehouses pré-existentes**: `BuildingDataManager.createFrom` (NBT e novo) → `BuildingEntry.produceBuilding` percorre `getModuleProducers()`, logo todos os prédios já construídos ganham a aba automaticamente ao carregar.
4. **View cliente**: `getWindow()` da `*ModuleView`, `isPageVisible() = true`, `getIconResourceLocation()` (PNG 20×20), `getDesc()` translatável.
5. **Simetria obrigatória**: `BuildingEntry.produceBuildingView` só cria views para `producer.hasView()` (`viewProducer != null`), e `AbstractBuildingView.deserialize` faz `moduleViews.get(runtimeID)` — se não houver view ou o `runtimeID` divergir, aborta a leitura com erro e a aba desaparece. Módulo **stateless**: `serializeToView` não escreve bytes e `deserialize` não lê bytes.
6. `OpenGuiWindowTriggerMessage` enviado ao abrir a aba só dispara o trigger de advancement nativo — inofensivo, sem loop.

---

## 3. Integração MineColonies: APIs verificadas e armadilhas de bytecode

> **Para um guia abrangente** de arquitetura, pontos de extensão, registries, módulos/abas, EventBus, cidadãos/jobs/IA, RequestSystem, racks, pathfinding nativo, persistência e checklist de add-on, consulte **`GUIA_MINECOLONIES_MODDING.md`** (mesma pasta, toda ancorada em `javap` do JAR `1.20.1-1.1.1318`). Esta seção mantém o resumo operacional das lições da sessão.

### 3.1 Como verificar sem adivinhar (comando pronto)
Os JARs mapeados do ForgeGradle ficam em:
```
%USERPROFILE%\.gradle\caches\forge_gradle\deobf_dependencies\com\ldtteam\<mod>\<versao>\<mod>-<versao>_mapped_official_1.20.1.jar
```
**Procurar nessa subpasta** (`deobf_dependencies`), não varrer `.gradle\caches` inteiro (varredura recursiva demora >1 min). `modules-2\...\blockui-1.20.1-1.0.193.jar` é o JAR **não mapeado** (nomes SRG) — usar sempre o `_mapped_official_1.20.1.jar`.

```powershell
$javap = "C:\Program Files\Java\jdk-17\bin\javap.exe"
$mc = "$env:USERPROFILE\.gradle\caches\forge_gradle\deobf_dependencies\com\ldtteam\minecolonies\1.20.1-1.1.1318_mapped_official_1.20.1\minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar"
& $javap -cp $mc com.minecolonies.api.colony.IColony            # assinaturas (inclui -p para private)
& $javap -c -p -cp $mc com.minecolonies.core.entity.citizen.EntityCitizen  # bytecode (ordem de chamadas)
```

### 3.2 Contrato verificado (resumo útil)
- `IMinecoloniesAPI.getInstance().getColonyManager()` / `.getEventBus()`
- `IColonyManager`: `getColonies(Level)`, `getColonyByWorld(int, Level)`, `getColonyByDimension(int, ResourceKey<Level>)`, `getColonyViews(Level)`
- `IColony`: `getID()`, `getName()`, `getDimension()`, `getWorld()`, `getCitizenManager()`, `getServerBuildingManager()`, `getWayPoints()`, `addWayPoint(BlockPos, BlockState)`
- **`IBuilding.getHandlers()` NÃO devolve os racks**! Devolve inventários de trabalhadores + capability do TE. A Warehouse guarda itens em `TileEntityRack`:
  - `AbstractTileEntityWareHouse.getMatchingItemStacksInWarehouse(Predicate<ItemStack>)` → `List<Tuple<ItemStack, BlockPos>>`
  - `TileEntityWareHouse.getRackForStack(ItemStack)` → `BlockEntity` do rack
  - `AbstractTileEntityRack.getInventory()` → `IItemHandlerModifiable`
  - No `colonyN.dat`, o array `building.Containers` lista as posições **exatas** dos racks (`{"X","Y","Z"}`) — muito mais rápido do que varrer regiões inteiras!
- `IRegisteredStructureManager.getWareHouses()` → `List<IWareHouse>`; `IWareHouse.getTileEntity()`; `IWareHouse.getPosition()`
- `ICitizenData`: `getId()`, `getJob()`, `getEntity()`, `getColony()` (herdado de `ICitizen`)
- `AbstractEntityCitizen`: `getNavigation()` **já retorna `AbstractAdvancedPathNavigate`**, `getCitizenData()`, `getInventoryCitizen()`, `getCitizenColonyHandler()` → `ICitizenColonyHandler.getColonyId()`
- `IMinecoloniesNavigator.setPathJob(AbstractPathJob, BlockPos, double, boolean)`, `getPathResult()`
- `AbstractAdvancedPathNavigate.stop()` (zera `pathResult`), `isDone()`, `getPathingOptions()`
- `PathJobMoveToLocation(Level, BlockPos, BlockPos, int, Mob)`, `static isJobFor(PathJob, BlockPos)`
- `WorldUtil.isBlockLoaded(LevelAccessor, BlockPos)`, `isEntityBlockLoaded(LevelAccessor, BlockPos)`
- `ModTags.pathingBlocks` (`minecolonies:pathblocks`)
- `CitizenDiedModEvent.getCitizen()` e **`getDamageSource()`** (não `getSource()`)
- `net.minecraft.world.Difficulty` (não `net.minecraft.world.level.Difficulty`)

### 3.3 Identidade composta obrigatória `(colonyId, citizenId)` e `(dimension, colonyId)`
**Descoberta crítica**: `CitizenManager` mantém `topCitizenId` **por colónia**. No mundo de teste, o cidadão `14` existia simultaneamente nas colónias 1, 2 e 3; o `citizenId=1` existe em toda colónia. E `colony1.dat` existe tanto em `minecraft/overworld/` quanto em `the_nether/`, ou seja, `colonyId` repete-se entre dimensões.

**Regras**:
- Todo mapa de IA salva, courier ocupado, tracking de morte e destaque usa chave **`colonyId + ":" + citizenId`** (e dimensão quando multi-dimensão). Nunca `Map<Integer, ...>` só por `citizenId`.
- `onCitizenDied` **primeiro** confirma que o manifesto não terminal casa com `(originColonyId, citizenId)`; **só depois** chama `forget(colonyId, citizenId)` e `clearTracking`. Caso contrário, a morte de um cidadão comum de outra colónia com o mesmo ID mexe na entrega alheia.
- `IColonyManager.getColonyByWorld(id, level)` usa a capability `COLONY_MANAGER_CAP` daquele `Level`; validar sempre `colony.getDimension().location().equals(level.dimension().location())`.

### 3.4 Ordem real da morte (bytecode de `EntityCitizen.die()`)
Offsets verificados: `InventoryUtils.dropItemHandler(citizenData.getInventory(), ...)` (~300) e `removeCivilian` (~535) executam **ANTES** de `EventBus.post(new CitizenDiedModEvent(...))` (~632).

**Consequência**: nenhum item pertencente a uma missão pode ficar em `InventoryCitizen` — no handler de morte o inventário já está vazio e removido. Usar **escrow durável** no `SavedData` (§4).

### 3.5 [MineColonies] Estafeta exclusivo e suspensão de IA
- **Seleção**: só `ICitizenData` com `getJob() != null`, `getJobRegistryEntry() != null` e `ModJobs.DELIVERY_ID.equals(getKey())` (`JobDeliveryman`). **Nunca `getJoblessCitizen()`**. Excluir `citizenId`s ocupados **na colónia de origem** (não globalmente).
- **Classe de IA**: `TransportWorkerAI extends com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic<JobDeliveryman, AbstractBuilding>` — **não `AbstractAISkeleton`**, porque o MineColonies faz casts sem guarda para `AbstractEntityAIBasic` em `EntityCitizen.interact`, `CitizenAI` e `AbstractJob.getWorkerAI`. `tick()` noop; `canGoIdle()` herdado retorna `false`.
- **Precondições de `suspend`**: entidade presente e `!isDeadOrDying()`, `job instanceof JobDeliveryman`, `workBuilding instanceof AbstractBuilding` (caso contrário o construtor de `AbstractEntityAIBasic` chama `setJob(null)`).
- **Armadilha real da `0.1.2`**: `CourierSelection.requireDeliveryman` devolvia um `fallback` sem entidade carregada → `CourierAiSuspension.suspend` retornava `false` silenciosamente e o manifesto repetia «aguardando IA disponível do estafeta 14» por 13 minutos. **Sempre checar o retorno de `suspend`** e logar o motivo exato (sem entidade / morrendo / job inválido / `workBuilding` inválido / chunk descarregado); nunca deixar loop mudo.
- **`restore` em todos os caminhos** (sucesso, falha, cancelamento, stuck irrecuperável, catch, morte): se entidade ausente/morrendo ou `job == null`, só remove `SavedAi`; se `workAI` não é `TransportWorkerAI`, retorna; mesma entidade → `setWorkAI(saved.ai())`; entidade recriada com `workBuilding` válido → `job.createAI()`; senão `setWorkAI(null)`; terminar com `job.resetAI()`. Idempotente: não sobrescrever `SavedAi` se `current` já é `TransportWorkerAI`.

### 3.6 [MineColonies] Pathfinding nativo: duas armadilhas perigosas de `setPathJob`
Bytecode de `MinecoloniesAdvancedPathNavigate.setPathJob`:
1. **Sumiço do colono (`entity.discard()`)**: se o chunk do `dest` novo **e** o chunk de `oldJob.getDestination()` estiverem descarregados, a entidade é descartada. **Nunca chamar `setPathJob` com destino em chunk descarregado**; usar `WorldUtil.isBlockLoaded` (status FULL) para escolher um ponto carregado no segmento, ou não despachar.
2. **Teleporte + pausa de 6000 ticks**: se `start.distSqr(destination) > 810000` (>900 blocos), o nativo teleporta o cidadão para casa e pausa a IA. **Fatiar pernas em ≤ 700 blocos** (`MAX_NATIVE_LEG_DISTANCE = 700.0D`), procurando ao longo do segmento um ponto ≤700 blocos e em chunk carregado.

Demais regras:
- `entity.getNavigation()` já é `AbstractAdvancedPathNavigate` → **pattern match `if (x instanceof AbstractAdvancedPathNavigate nav)` não compila** ("expression type is a subtype of pattern type"). Fazer `final AbstractAdvancedPathNavigate nav = entity.getNavigation(); if (nav == null || !(nav instanceof IMinecoloniesNavigator mcNav)) return false;`.
- Preservar opções nativas: `PathingOptions options = new PathingOptions(); if (nav.getPathingOptions() != null) options.importFrom(nav.getPathingOptions()); options.withOnPathCost(onPathCost); job.setPathingOptions(options);`
- **Dedup**: não recriar `PathJob` se já existe `PathResult` ativo (`IN_PROGRESS_COMPUTING`, `CALCULATION_COMPLETE`, ou `IN_PROGRESS_FOLLOWING`/`COMPLETE` com `!nav.isDone()` e não cancelado) para o mesmo destino (`PathJobMoveToLocation.isJobFor`) ou à frente no segmento.
- **Stuck real**: só contar ausência de movimento se entidade presente **e** em chunk entity-ticking (`WorldUtil.isEntityBlockLoaded`) **e** alvo em chunk carregado. Âncora `1.5²`; após `STUCK_TICKS` (1200 = 60 s) chamar `nav.stop()` (marca `CANCELLED` e zera `pathResult`, liberando novo `setPathJob`) e re-despachar; após 3 retries, marcar recuperável sem falsa morte.
- **Proteção de dano**: cancelar `LivingDamageEvent` para estafeta protegido se `source.is(DamageSourceKeys.STUCK_DAMAGE)` (qualquer dificuldade) ou `Difficulty.PEACEFUL && !(source.getEntity() instanceof Player)`.

### 3.7 Multi-Warehouse e chunks descarregados (descoberta de campo da `0.1.2`)
**Evidência real** do mundo de teste (`colony1.dat`, colónia `Whitestone`): **3 Warehouses** em `(-7377,85,-1406)` (12 racks), `(-7358,71,-1388)` (184 racks) e `(-7609,63,-1428)` (184 racks). O jogador estava em `(-7376.9,85.0,-1407.3)` — em cima da **primeira** Warehouse da lista (`get(0)`), a pequena — enquanto o ferro estava na segunda, a ~28 blocos. Colónia 2 (`Cavernmor`) e 3 (`steweartland`) estavam a ~417 e ~760 blocos, fora da view distance de 12 chunks (~192 blocos), logo as suas Warehouses ficavam **descarregadas**.

**Regras para qualquer projeto com múltiplos contêineres por entidade**:
- Se a GUI abre um contêiner específico (`warehousePos`), **validar no servidor** que `warehousePos` pertence a um `IWareHouse` da colónia e usar **exatamente esse** em toda a operação (consultar estoque, origem, destino, mensagens). **Nunca esconder `getWareHouses().get(0)` num `ColonyAccess.warehousePos`/`firstWarehouse`** — é a causa exata de `Warehouse de origem não possui a carga completa` e `Warehouse de destino descarregada ou sem a carga solicitada`.
- Se a semântica for «todas as Warehouses da colónia», iterar **explicitamente** todas e somar disponibilidade, reportando qual Warehouse tem o quê.
- Com `unloadedBehavior = SIMULATED_ADVANCE`, a viagem pode avançar sem entidade em chunk entity-ticking, mas **mutação de TileEntity é adiada** (`PendingPhysicalMutation`) e concluída assim que o chunk carrega (`completePendingIfLoaded`). Nunca tratar chunk descarregado como inventário vazio.

---

## 4. Persistência, write-ahead e crash-safety (revisão A3)

### 4.1 Isolamento por dimensão (bug real de WA partilhado)
- `level.getDataStorage()` retorna `getChunkSource().getDataStorage()`; `ServerChunkCache` cria **um `DimensionDataStorage` próprio por dimensão** em `DimensionType.getStorageFolder(dimension, levelDir)/data`:
  - Overworld: `<mundo>/data/`
  - Nether: `<mundo>/DIM-1/data/`
  - End: `<mundo>/DIM1/data/`
- **`server.getWorldPath(LevelResource.ROOT)/data` resolve para `<mundo>/data` em TODAS as dimensões** (`LevelResource.ROOT` tem id `"."`). Um arquivo auxiliar gravado lá é partilhado: Nether/End liam, sobrescreviam e apagavam o WA do Overworld, podendo suspender o tick alheio indefinidamente.
- **Solução**: todo arquivo auxiliar durável usa:
```java
Path dir = DimensionType.getStorageFolder(level.dimension(),
        level.getServer().getWorldPath(LevelResource.ROOT)).normalize().resolve("data");
Path durable = dir.resolve("colonylogistics_writeahead.dat");
```
- Validar dimensão de `TAG_WRITE_AHEAD` e de `PendingPhysicalMutation` no load (`isWriteAheadForCurrentDimension`); entradas órfãs ou de outra dimensão vão para **quarentena** (tag NBT separada), nunca travam o boot.

### 4.2 Write-ahead: ordem estrita de commit/rollback
Ordem obrigatória em `commit` e `rollback` (era o bug nº 1 do WA órfão da `0.1.2`):
1. Atualizar `manifests` / `ledger` / `escrow` **em memória** a partir do estado alvo;
2. **`writeAhead = null` ANTES de persistir**;
3. `setDirty(); flushMain();` (grava `colonylogistics_deliveries.dat` **já sem `TAG_WRITE_AHEAD`** e com o estado `after`/`before`);
4. `deleteDurableWriteAhead()` **por último**.

> **Por que**: a ordem antiga fazia `flushMain()` antes de `writeAhead = null` e não voltava a gravar. Resultado: `.dat` com `after` já aplicado + `TAG_WRITE_AHEAD` antigo. Um crash de GUI deixava esse WA órfão no disco para sempre. Com a ordem nova, uma queda entre (3) e (4) deixa no máximo o arquivo dedicado sobressalente, curado por `alreadyCommitted` no boot.

Escrever o arquivo WA dedicado **atomicamente** (`.tmp` → rename) **antes** de qualquer extração/inserção de itens. `WriteAheadSpec` contém `op`, `before`, `beforeLedger`, `after`, `afterLedger`, `dimension`, `originPos`, `destPos`, `inFlight`, `beforeEscrow`, `afterEscrow`.

### 4.3 Invariante de custódia e escrow durável
- **Regra**: `custody == WITH_COURIER` ⇔ `escrow[manifestId]` contém **exatamente** `manifest.cargo`. Qualquer outra custódia ⇒ escrow vazio.
- `transact` define `afterEscrow = cargo` apenas quando `afterCustody == WITH_COURIER` (para `DELIVERED_TO_TARGET`, escrow fica vazio).
- `releaseEscrowTo` **insere fisicamente na Warehouse antes** de o `commit` limpar o escrow — nunca há janela sem carga nem duplicação.
- **Nunca reinserir itens no `catch` de `transact`**: a mutação física é auto-reversível (`IItemHandlerModifiable.setStackInSlot` / `extractItem`/`insertItem` com rollback interno), e `data.rollback()` restaura `beforeEscrow`. Reinserir no catch cria itens do nada.
- `recordWriteAhead` aceita apenas **1 WA por dimensão**: se já houver WA pendente, lançar antes do `try` de `transact`, para que a exceção não dispare `rollback()` do WA de **outro** manifesto.
- `commit` valida conservação de carga entre `before` e `after`.
- Conversão domínio ↔ Minecraft: `CargoEntry(itemId, count, nbtCanonicalBase64)`, NBT **canonicalizado** (ordem determinística de chaves) antes de Base64; `toItemStacks` subdivide contagens por `maxStackSize`; validar `itemId` e NBT no load.

### 4.4 `WriteAheadPolicy` pura (testável sem Minecraft)
Extrair a decisão para `domain.*` recebendo apenas records de domínio / `PhysicalCargo`:

| Situação | Decisão |
|---|---|
| `alreadyCommitted`: manifesto, ledger e escrow persistidos iguais a `after`/`afterEscrow` (`inFlight` vazio) | `COMMIT` idempotente (cura WAs órfãos de versões antigas no primeiro boot, sem depender de chunks) |
| Op **não física** conhecida **E** `inFlight.isEmpty()` **E** `merge(beforeEscrow) == merge(afterEscrow)` | `COMMIT` mesmo com chunk descarregado ou `antes == depois` ambíguo |
| Op física (ou desconhecida) com `anyUnknown` (snapshot vazio, `!known()`, ou dimensão divergente) | `KEEP_PENDING` (nunca adivinhar!) |
| Op física conhecida: `matchesAfter && !matchesBefore` | `COMMIT` |
| Op física conhecida: `matchesBefore && !matchesAfter` | `ROLLBACK` |
| Ambos `true` | `COMMIT` só se `inFlight` vazio e escrows iguais; senão `KEEP_PENDING` |
| Ambos `false` | `RECOVER_IN_FLIGHT` se `inFlight` não vazio e callback disponível (credita `inFlight` no escrow e re-observa), senão `KEEP_PENDING` |

Ops não físicas verificadas neste projeto (7): `CREATE_RESERVE`, `CREATE_CLAIM`, `DISPATCH_PICKUP`, `CLEAR_COURIER`, `RECOVER_REASSIGN`, `COMPLETE_DONE`, `CANCEL_RELEASE`. A checagem de `inFlight` vazio + escrows iguais impede que um nome de op não física «limpe» um delta de carga real.

### 4.5 `tick()` nunca suspende globalmente por causa de WA
**Erro da `0.1.1`**: `if (hasPendingWriteAhead()) { LOGGER.error("tick suspenso..."); return; }` gerava **20 ERROR/s** e travava **todas** as entregas da dimensão.
**Padrão correto**:
- Retentar `reconcilePendingWriteAhead(observeAll(), this::recoverInFlight)` a cada `WA_RETRY_INTERVAL_TICKS = 100` (primeira tentativa imediata com `lastWaRetryTick = -100`).
- `observeAll()` inclui `observeFor(wa.after(), wa.afterLedger())` mesmo quando o manifesto do WA ainda não existe em `manifests`.
- No loop de manifestos, pular **apenas** o `waId`; os demais continuam a avançar.
- Log de espera `logWaitingThrottled` (WARN, no máximo 1× a cada 400 ticks, **sem stack trace**) — no `catch` do loop, se `hasPendingWriteAhead()` for true, usar o mesmo throttled em vez de `LOGGER.error`.
- Ao resolver, restaurar ledger em memória, limpar tracking e remover a entrada correspondente de `bootIssues`.

### 4.6 Reconciliação de boot sem falsos positivos
- **Nunca** comparar estoque global de Warehouse partilhada contra custódia de manifesto (contém itens de outras entregas, colónias e jogadores).
- Fazer checagem **estrutural** (`CargoLedger.reconcileWithExpected`): manifesto sem ledger, ledger órfão ou duplicado, `kind`/carga divergentes, e estados terminais com custódia compatível (`DONE` exige `DELIVERED_TO_TARGET`; `CANCELLED`/`FAILED` exigem `RELEASED`/`RETURNED_TO_SOURCE`).
- Conferência determinística do escrow para `WITH_COURIER`: `escrow.getOrDefault(id, List.of()).equals(m.getCargo())` — independe de chunk.
- `expectedPhysical` **nunca retorna `null` por `originPos`/`destPos` nulos**: posição nula é curinga em `PhysicalCargo.matches`; `null` só se `record == null || manifest == null` (senão vira falso «manifesto sem ledger»).
- `PendingPhysicalMutation` legítima é `INFO` (concluída no tick quando o chunk carrega), não `ERROR` de boot.
- **Manifesto sem ledger** (`recoverMissingLedger`): com escrow, devolver **exatamente** o escrow à origem (`OP_CANCEL_WITH_STASH` se carregada; se descarregada, `restoreCourierById` + espera throttled); **sem escrow, nunca inserir itens** (`OP_CANCEL_RELEASE` → `CANCELLED`/`FAILED`, `RELEASED`, `lastError="ledger_recovered"`).

---

## 5. Máquina de estados, histórico e UX de GUI

### 5.1 Conhecer os limites reais da máquina de estados antes de prometer uma ação
Exemplo verificado (`DeliveryStateMachine`):
- Terminais absorventes: `DONE`, `CANCELLED`, `FAILED` nunca saem de si.
- `RETURNING` → apenas `DONE` / `RECOVERABLE` / `FAILED`. **Não** `RETURNING → CANCELLED` (foi por isso que 8 cliques no `X` falharam com `Cancelamento não permitido no estado RETURNING`).
- `RECOVERABLE` → `PREPARING` / `CANCELLED` / `FAILED` (**nunca `RECOVERABLE → DONE` direto**).
- `cancel()` só antes da entrega final e exige custódia condizente com `CargoLedger.reconcileWithExpected`.

**Regra de UX**: o botão de cancelamento só aparece ativo quando `stateMachine.canCancel(...)` **e** a custódia permitem; caso contrário, fica desabilitado ou ausente, com texto explicativo («já entregue, a finalizar»). Nunca oferecer um botão que gera erro ao clicar.

### 5.2 Carga já entregue não precisa de estafeta físico para concluir
**Bug da `0.1.2`**: manifesto `4c04e917` passou 13 min em `RETURNING` + `DELIVERED_TO_TARGET` + escrow vazio repetindo «aguardando IA disponível do estafeta 14 para retorno». A carga já estava na Warehouse de destino; só faltava assinar o fim.
**Padrão correto**: se `custody == DELIVERED_TO_TARGET` e o escrow está vazio, concluir diretamente `DONE` por uma **op não física** (`OP_COMPLETE_DONE`, que já pertence a `NON_PHYSICAL_OPS`) **sem exigir entidade/courier suspenso** — restaurando a IA do courier (`restoreCourierById`) se ele existir. Aplicar o mesmo em `handleRecoverable`/`markRecoverableWithoutCourier` e em `handleReturning` quando não há courier utilizável.

### 5.3 Histórico: gravar em TODA transição para `DONE` + backfill
**Bug da `0.1.2`**: `handleReturning` transitava para `DONE` via `OP_COMPLETE_DONE` **sem chamar** `recordDeliveredHistory` (só `deliverToDestination`, `completePickupReturn` e `recoverPickupToOriginAfterDeath` chamavam). Resultado confirmado no `.dat`: **2 manifestos `DONE` e `history: []`**.
**Regras**:
- Chamar `recordDeliveredHistory` em **todos** os caminhos que chegam a `DONE` (inclusive `handleReturning`/`OP_COMPLETE_DONE`).
- **Deduplicar por `(manifestId, itemId)`**, nunca por `history.contains(entry)`: `DeliveryHistoryEntry` é `record` e o `equals` inclui `timestamp`, então um re-registo com outro timestamp passa a «não conter».
- **Backfill idempotente no boot/load**: para manifestos já `DONE` sem entrada de histórico, inserir a(s) entrada(s) correspondentes. É assim que se cura um mundo existente **sem editar `.dat` à mão**.
- **Direção do histórico** depende do `DeliveryKind`:
  - `SEND`: `origin` envia, `dest` recebe;
  - `PICKUP` (pedir): `origin` é o **requisitante que recebe**, `dest` é a colónia **fornecedora que envia**.
  > **Lição de modelagem**: se num projeto novo `origin`/`dest` tiverem significados que se invertem conforme a operação, **renomeie os campos pelo papel físico** (`sourceColonyId`, `providerColonyId`, `requesterColonyId`) para evitar ambiguidade em código e na UI.

### 5.4 Mensagens de erro específicas e `REFRESH` destrutivo
- **Erro combinado é anti-UX**: `Warehouse de destino descarregada ou sem a carga solicitada` impede o jogador de distinguir (a) Warehouse errada (`get(0)`), (b) chunk descarregado, (c) item em falta. Separar verificações sequenciais com dados concretos:
  - `Warehouse (-7358,71,-1388) da colónia Whitestone em chunk descarregado — aproxime-se dela;`
  - `Faltam minecraft:iron_ingot: disponível 12, solicitado 64;`
  - `Sem estafeta (Deliveryman) livre na colónia Whitestone;`
  - `A colónia não possui Warehouse construída.`
- **`REFRESH` não pode apagar erro**: `REFRESH` devolveu `status = ""` e `Window.update` fazia `status.setText("")`, limpando a mensagem de erro da ação anterior (no print do jogador a linha de status estava vazia). Preservar o último `status` no cliente/servidor até uma nova ação ou até o erro ser resolvido; `REFRESH` só atualiza listas.
- **Traduzir tudo na GUI**: estados (`RETURNING` → «A regressar»), nomes de itens (`new ItemStack(item).getHoverName()` em vez de `minecraft:iron_ingot`), nome da colónia (`colony.getName()`), coordenadas/ID como informação secundária.
- **Evitar campos de texto obrigatórios** em GUI de jogador (IDs numéricos, `minecraft:...`, quantidade digitada): geram erro de digitação, ambiguidade de label (`«Colónia destino»` significa fornecedor no «Pedir» e recetor no «Enviar») e má acessibilidade.

### 5.5 Especificação de UI 100% clicável (padrão reutilizável)
Quando o jogador pedir «sem digitar nada, só clicar», desenhar 4 seletores em sequência + confirmação:

| Passo | Controlo | Conteúdo |
|---|---|---|
| 1. Direção | Toggle / 2 botões | `Enviar` (da minha colónia → colónia escolhida) vs `Receber / Pedir` (colónia escolhida → minha colónia). Ajuda dinâmica que explica quem envia e quem recebe |
| 2. Colónia | `<list>` rolável | Colónias da mesma dimensão: nome, ID, distância, nº de Warehouses e indicador «carregada / descarregada»; excluir ou sinalizar a própria colónia |
| 3. Item | `<list>` rolável com `<itemicon>` | Ícone + nome localizado + contagem disponível. Para `Enviar`: itens na Warehouse aberta / todas da minha colónia. Para `Receber`: itens da colónia fornecedora (snapshot do servidor ao selecionar colónia) |
| 4. Quantidade | Botões `−64`, `−16`, `−1`, valor grande, `+1`, `+16`, `+64`, `1 stack`, `Máx` | Limitada ao disponível e ao teto do mod (ex.: `1..512`) |
| Confirmar | Botão grande com rótulo dinâmico | `Enviar agora` / `Pedir agora`; validação e mensagens de erro específicas na linha de status |

- **Servidor sempre revalida**: `itemId` em `BuiltInRegistries.ITEM`, `count` dentro do limite, estoque real, distância do jogador, colónia e Warehouse corretas — nunca confiar no cliente.
- Ao mudar a direção ou a colónia, **limpar/recalcular** item e quantidade para não deixar seleção inválida (ex.: item que não existe na fonte).

---

## 6. Rede, threading e client-side safety

- Registar `SimpleChannel` (`colonylogistics:main`, protocolo `"1"`) no `FMLCommonSetupEvent`; IDs estáveis por mensagem; `NetworkDirection.PLAY_TO_SERVER` / `PLAY_TO_CLIENT`.
- Handler: `ctx.get().enqueueWork(() -> { ... }); ctx.get().setPacketHandled(true);` — nunca tocar em mundo/GUI direto na thread de rede (NetTy).
- **Isolamento client-only**: referenciar classe `client.*` num método de pacote comum carrega a classe no servidor dedicado e dá `NoClassDefFoundError`. Usar:
```java
DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAction.run(msg));
```
com `ClientAction` como **classe interna estática** (ou classe separada só referenciada dentro do lambda). Aplicar também no `ClientSetup` do mod.
- **Não enviar `ItemStack` em mensagens de GUI customizadas** quando basta `itemId: String` (`writeUtf(s, 256)`), `count: int`, `UUID`, `BlockPos`, `enum`: pacote menor, sem problemas de NBT/payload máximo. Limitar listas (`MAX_ENTRIES = 250`).
- **Validação obrigatória de toda mensagem C2S no servidor**:
  1. `player.serverLevel()` é `ServerLevel` e colónia existe **nessa dimensão** (`colony.getDimension().equals(level.dimension())`);
  2. `warehousePos` casa com `wh.getPosition()` de alguma Warehouse da colónia;
  3. `player.distanceToSqr(warehousePos + 0.5) <= 100.0D` (≤10 blocos) — sem isso, cliente modificado envia ações de qualquer lugar do mapa;
  4. Permissões: `CANCEL` só para `originColonyId` ou `destColonyId`; ações de admin só com OP;
  5. `itemId` existe em `BuiltInRegistries.ITEM` e != `Items.AIR`; `1 <= count <= 512`; `peerColonyId != colonyId` e parceiro existe na mesma dimensão.

---

## 7. Domínio puro e testes JUnit sem Minecraft

Separação de pacotes que permitiu 41 testes JUnit rápidos sem carregar o jogo:

| Pacote | Responsabilidade | Pode importar Minecraft? |
|---|---|---|
| `domain.*` | `CargoLedger`, `DeliveryStateMachine`, `WriteAheadPolicy`, `RoutePlan`, `CargoEntry`, `DeliveryHistoryEntry` | **NÃO** (zero `net.minecraft`/`net.minecraftforge`/`com.minecolonies`) |
| `storage.*` | `SavedData`, NBT, serialização, quarentena, write-ahead em disco | Sim |
| `logistics.*` | Máquina de estados operacional, rotas, agendamento por tick | Sim |
| `integration.*` | Adaptadores de `IColonyManager`, `IWareHouse`, `IMinecoloniesNavigator` | Sim |
| `gui.*` / `command.*` / `network.*` | Entrada do jogador; **nunca** acessam inventário diretamente, só via `CargoLedger`/`DeliveryManager` | Sim |

**Técnica**: quando uma política parece depender de `ItemStack` ou `ServerLevel`, extrair um tipo de domínio (`PhysicalCargo(location, pos, dimension, cargo, known)`) e passar apenas observações já coletadas para a função pura. Assim `WriteAheadPolicy` é provada por JUnit sem iniciar Minecraft.
**Testes de recursos** (`PackMetadataResourceTest`) são puros: leem `build/resources/main` via `getResourceAsStream`, validam `pack.mcmeta`, XML, PNG, chaves `$(...)` nos 3 idiomas, UTF-8 sem BOM e `version` em `mods.toml`.

---

## 8. Diagnóstico forense: ground truth antes de adivinhar

Hierarquia de confiabilidade (usar **nesta ordem**):

1. **Logs completos** — `logs/latest.log` e `logs/debug.log`. Ler um bloco ao redor da linha, não só a linha isolada (`Get-Content $log -Encoding UTF8 | Select-Object -Skip 425 -First 40`; `Select-String -Path $log -Pattern "ColonyLogistics" -Encoding UTF8`). Montar **linha do tempo** com timestamps, UUID de manifesto e IDs de colono. Atenção: sem `-Encoding UTF8`, o PowerShell 5.1 mostra `j?` no lugar de `á` — é **falso mojibake de leitura**, não corrupção do mod.
2. **Arquivos persistidos (READ-ONLY)** — `nbt_dump.py` (§10) lê `SavedData` e `.mca` sem abrir o jogo e sem escrever nada. **Nunca editar `.dat` à mão.** Atenção: o arquivo em disco reflete o **último save**, não o estado em memória do servidor ainda rodando (no caso real, o snapshot era das 18:08:10 enquanto o jogo concluiu uma entrega às 18:21:31; um save posterior já mostrava `DONE` e `history: []`).
3. **Código do próprio mod + bytecode das dependências** — `javap -c -p` resolve «por que esta chamada não faz o que espero» (ex.: ordem em `EntityCitizen.die()`, `setPathJob`, `Pack.readPackInfo`).
4. **Screenshot / OCR** — último recurso. OCR do Minecraft (fonte pixelada 1×/2×) falha muito: WinRT exige pacote de idioma (`en-US` não estava instalado) e `Words[0]` devolve `Object[]`; GDI+ em PowerShell 5.1 falha por binding de overloads. **Use `png_ascii.py`** (parser PNG puro + ASCII determinístico, §10), que leu a GUI real sem alucinação. Logs e NBT são sempre mais fiáveis que OCR.

**Regra de disciplina**: se uma ferramenta de diagnóstico falhar 1–2 vezes, **mude de estratégia** (não insista em 30 variações de OCR). Nunca enviar chamadas de ferramenta vazias.

---

## 9. PowerShell 5.1 e Python no Windows: armadilhas reais

### 9.1 Caminhos e executáveis
- Caminhos com espaços (`teste mc`, `Novo mundo`, `Program Files`): sempre entre aspas e invoque executáveis com `&`:
  ```powershell
  & "C:\Program Files\Git\cmd\git.exe" status --short
  & "C:\Program Files\Java\jdk-17\bin\javap.exe" -cp $jar com.minecolonies.api.colony.IColony
  ```
- Ferramentas deste PC (podem não estar no `PATH` da sessão):
  - Git: `C:\Program Files\Git\cmd\git.exe`
  - GitHub CLI: `C:\Program Files\GitHub CLI\gh.exe`
  - JDK 17: `C:\Program Files\Java\jdk-17\bin\` (`javap`, `jar`, `jshell`, `java`)
  - Python 3.13: `python` (sem Pillow)
- Definir `$env:GIT_TERMINAL_PROMPT="0"; $env:GCM_INTERACTIVE="never"` para git nunca abrir prompt interativo que trave o agente.
- **Sempre passar `workdir` explícito** ao executar `.\gradlew.bat` (o diretório padrão de certos contexts de shell pode não ser o projeto).

### 9.2 Encoding
- **Ler** arquivos Java/JSON/log: `Get-Content -Encoding UTF8`, `Select-String -Encoding UTF8`. Sem `-Encoding UTF8` há mojibake falso.
- **Escrever** UTF-8 sem BOM: `[System.IO.File]::WriteAllText($path, $texto, [System.Text.UTF8Encoding]::new($false))`.
- Se a consola cortar acentos: `[Console]::OutputEncoding = [System.Text.Encoding]::UTF8`.

### 9.3 .NET / WinRT no PowerShell 5.1
- `New-Object Tipo($a * $b)` falha por parsing → usar `[Tipo]::new($a * $b)`.
- `DrawImage($img, $x, $y, $w, $h)` com expressões separadas por vírgulas falha por binding de arrays → pré-criar `[System.Drawing.Rectangle]::new(...)` e passar variáveis.
- `Add-Type -TypeDefinition @' ... '@` usa here-string **literal** (aspas simples) para `$` do C# não ser interpolado; manter sintaxe C# aceita pelo compilador do PS 5.1 (sem interpolação `$"..."`).
- WinRT OCR: idioma precisa estar instalado (`Windows.Globalization.Language`); `@($line.Words) | Select-Object -First 1` porque `Words[0]` pode devolver `Object[]`.

### 9.4 Python no PowerShell (evite `python -c` com escapes)
`python -c "...\"...\""` quebra com `SyntaxError: unterminated string literal` por causa da reescrita de `\"` pelo PowerShell. **Use uma destas duas formas imunes**:

```powershell
# Forma 1: here-string literal via stdin (melhor para trechos curtos)
@'
import json, sys
print(sys.version)
'@ | python -

# Forma 2: gravar arquivo .py temporário e executar (melhor para >5 linhas)
```
Outras armadilhas:
- `argparse`: `--near -7400,-1420` **falha** (`expected one argument`) porque `-7400,-1420` não casa com `^-\d+$` (número negativo) e parece flag. Usar `--near -7400 -1420` (dois inteiros) ou `--near=-7400,-1420`.
- NBT: **nunca** indexar `root['data']` fixo (`KeyError: 'data'`); usar `root.get('data', root)`.

---

## 10. Ferramentas incluídas neste pacote

Ambas usam **apenas biblioteca padrão** do Python 3 e não têm efeitos colaterais ao importar.

### 10.1 `png_ascii.py` — leitor PNG → ASCII (sem Pillow)
Suporta color types 0/2/3/4/6, bit depths 1/2/4/8/16 e filtros PNG 0–4 (`zlib` + `struct`).

```powershell
python png_ascii.py print.png --info
python png_ascii.py print.png --auto-gui          # detecta maior janela de pergaminho (componente conexo 16x16)
python png_ascii.py print.png --grid --grid-rect 700,250,1200,800 --grid-step 10
python png_ascii.py print.png --rect 790,345,1130,380 --mode light --step 2
python png_ascii.py print.png --rect 790,415,1130,445 --mode red   --step 1
python png_ascii.py print.png --rect 790,470,1120,495 --mode mixed --step 1
```
- `dark`: texto escuro sobre fundo claro (`#` = luminosidade `< --threshold`, default 140).
- `light`: texto claro sobre fundo escuro (campos `<input>` do BlockUI).
- `red`: texto vermelho/erro (`r > g+30 e r > b+30`).
- `mixed`: `R` vermelho, `#` escuro, `+` meio-tom, `w` branco, `.` fundo.
- `guiScale=2`: cada pixel do jogo vira 2×2 na tela; `--step 2` reduz a largura, `--step 1` para letra fina.
- **Resultado verificado nesta sessão**: `--auto-gui` devolveu `--rect 728,296,1144,776` para a janela real em `728..1150 × 287..775`; `--mode light` revelou o conteúdo da caixa `peer`, `--mode dark` leu a lista «Em trânsito».

### 10.2 `nbt_dump.py` — leitor NBT `.dat` e região `.mca` (read-only)
Descomprime gzip/zlib/raw, não grava nada, usa `root.get('data', root)`, limita **listas** (nunca chaves de `dict`), e agrega ItemStacks `{id, Count}` recursivamente.

```powershell
# Explorar SavedData
python nbt_dump.py colonylogistics_deliveries.dat --keys
python nbt_dump.py colonylogistics_deliveries.dat --path manifests --limit 5
python nbt_dump.py colonylogistics_deliveries.dat --no-unwrap --keys   # envelope cru

# Encontrar prédios de um tipo (posições em location, racks em Containers)
python nbt_dump.py colony1.dat --path buildingManager.buildings --where type=minecolonies:warehouse --limit 0

# Region file: somar itens reais nos racks de um raio de chunks
python nbt_dump.py r.-15.-3.mca --near -7400 -1420 --radius 1 --be-filter rack --stacks
python nbt_dump.py r.-15.-3.mca --near=-7400,-1420 --radius 1 --be-filter warehouse
```
- `--limit 0` = sem truncamento de listas; `--full` = imprime também JSON completo no modo `--keys`.
- `--path` aceita chaves e índices de lista (`buildingManager.buildings.0.location`).
- `--where CHAVE=VALOR` filtra listas de dicts.
- **Uso combinado**: ler `building.Containers` no `colonyN.dat` para obter coordenadas exatas dos racks e depois `--near X Z --be-filter rack --stacks` no `.mca` correspondente (para `X,Z`, região `r.<(X>>4)>>5>.<(Z>>4)>>5>.mca`).

---

## 11. Caso real de estudo: a fatia `0.1.2` (como o diagnóstico foi feito)

Serve de exemplo de método para qualquer projeto futuro. **Sintomas relatados**: aba «Colony Logistics» abria (após correção do `pack.mcmeta`) mas entrega presa, erro ao pedir/enviar, histórico vazio, botão `X` rejeitado.

**Evidência e conclusões (todas verificadas)**:

| Evidência | Causa raiz | Correção de padrão (para `0.1.3` e projetos novos) |
|---|---|---|
| `4c04e917` de 18:08:25 às 18:21:13 repetindo «aguardando IA disponível do estafeta 14 para retorno» a cada 20 s; `DELIVERED_TO_TARGET`, escrow vazio, `courier=null`; às 18:21:31 reassignou estafeta 25 e foi `DONE` | Espera de courier físico para fechar entrega cuja carga já estava entregue; `suspend` falhava sem entidade carregada | Concluir `DONE` diretamente por `OP_COMPLETE_DONE` (não física) quando `DELIVERED_TO_TARGET` e escrow vazio; restaurar IA do courier se existir; checar e logar retorno de `suspend` |
| 8× `CANCEL` rejeitado com `Cancelamento não permitido no estado RETURNING` | Máquina de estados não permite `RETURNING → CANCELLED` | Ocultar/desabilitar `X` quando não permitido, com explicação; nunca expor ação inválida |
| `.dat` com **2 manifestos `DONE` e `history: []`** | `handleReturning` → `OP_COMPLETE_DONE` mudava para `DONE` sem chamar `recordDeliveredHistory` | Registar histórico em **toda** transição para `DONE`; dedup por `(manifestId, itemId)` (record `equals` inclui `timestamp`); backfill idempotente no boot |
| `PICKUP` rejeitado 2× (`Warehouse de destino descarregada ou sem a carga solicitada`) e `SEND` rejeitado (`Warehouse de origem não possui a carga completa`) | `ColonyAccess.warehousePos`/`firstWarehouse`, `WarehouseInventory` e `DeliveryManager.originPosFor`/`destPosFor` usavam sempre `getWareHouses().get(0)`; jogador estava em cima da Warehouse pequena (12 racks), o ferro estava na segunda (184 racks); colónias parceiras a 417–760 blocos com chunks descarregados | Usar `warehousePos` validado da aba aberta ou iterar todas as Warehouses explicitamente; separar mensagens «chunk descarregado» vs «item em falta» vs «Warehouse errada» |
| Linha de `status` vazia no print | `REFRESH` devolvia `""` e `Window.update` sobrescrevia `status.setText("")` | `REFRESH` não apaga status de erro |
| Lista ativa mostrava `RETURNING` cru e ID cru do item | Falta de tradução e de nome localizado | `Component.translatable`, `ItemStack.getHoverName()`, `colony.getName()` |
| Print ilegível por OCR | WinRT sem `en-US`, fonte pixelada, overloads GDI+ | `png_ascii.py`: `--auto-gui` + `--mode light`/`dark`/`red` a passo 1 |

**Dados do mundo de teste (referência para reprodutibilidade)**:
- Overworld: colónia **1** `Whitestone` centro `(-7429,80,-1423)`, 3 Warehouses `(-7377,85,-1406)` / `(-7358,71,-1388)` / `(-7609,63,-1428)`; colónia **2** `Cavernmor` centro `(-7827,63,-1499)`, Warehouse `(-7711,63,-1508)`; colónia **3** `steweartland` centro `(-7958,97,-1943)`, Warehouse `(-8007,86,-1919)`. Também existia `minecolonies/the_nether/colony1.dat` (mesmo `colonyId` noutra dimensão).
- Jogador `PONTO0` em `(-7376.9,85.0,-1407.3)`; view distance 12 chunks (~192 blocos).

---

## 12. Checklists, prompt de arranque e modelo de `AGENTS.md`

### 12.1 Checklist antes de editar qualquer arquivo
1. [ ] Ler `AGENTS.md` e a fase atual do `API_CONTRACT.md`.
2. [ ] Ler `LESSONS.md` e procurar erros já resolvidos que se aplicam.
3. [ ] Se tocar em API de terceiros: `javap -p` / `javap -c -p` no JAR mapeado **antes** de escrever código; registar a assinatura no contrato.
4. [ ] Confirmar que a alteração respeita: domínio puro, serviço transacional único, WA por dimensão, escrow durável, tickets temporários, nada de `.dat` manual.
5. [ ] Implementar + testes JUnit para toda lógica pura nova; atualizar testes de recursos se XML/versão mudaram.
6. [ ] `.\gradlew.bat clean build --console=plain`; ler `build/test-results/test/TEST-*.xml` e `logs/latest.log` completos.
7. [ ] Atualizar `LESSONS.md` (erros resolvidos) e `API_CONTRACT.md` (novas assinaturas/decisões).
8. [ ] Se é entrega do mod: bump `mod_version`, conferir `pack.mcmeta` + `mods.toml` dentro do JAR, verificar `Get-Process javaw`, **apagar JAR antigo** da pasta `mods` antes de copiar o novo, conferir SHA-256.
9. [ ] `git status --short` → `git add <arquivos>` → `git commit -m "<resumo>"` → `git push origin main` (nunca `--force`); confirmar `HEAD == origin/main` e árvore limpa.

### 12.2 Checklist de diagnóstico (GUI não abre / entrega presa / item sumiu)
1. [ ] `logs/latest.log` completo ao redor do primeiro erro (com `-Encoding UTF8`) e linha do tempo.
2. [ ] `nbt_dump.py --keys` / `--path` no `SavedData` do mod (dimensão certa: `<mundo>/data`, `DIM-1/data`, `DIM1/data`).
3. [ ] `nbt_dump.py` no `colonyN.dat` (`location`, `Containers`, `warehouse_couriers`) e no `.mca` (`--be-filter rack --stacks`).
4. [ ] `javap -c -p` na classe suspeita do JAR deobfuscado (ordem de operações, constantes, precondições).
5. [ ] Só se ainda faltar informação visual: `png_ascii.py --auto-gui` + `--grid` + `--rect ... --mode light|dark|red`.
6. [ ] Escrever a causa com evidência (arquivo:linha / tag NBT / offset de bytecode) **antes** de propor correção.

### 12.3 Prompt de arranque para dar a outra IA num projeto novo
> «Este projeto segue o `GUIA_REUTILIZAVEL.md` (na pasta `docs/`). Antes de qualquer alteração: leia `AGENTS.md`, `API_CONTRACT.md` e `LESSONS.md`; verifique toda assinatura de API de terceiros com `javap` no JAR deobfuscado da versão fixada e registe-a no contrato; nunca invente assinaturas, nunca edite `.dat` à mão, nunca modifique JARs de terceiros, nunca mova itens fora do serviço transacional único com write-ahead durável antes da mutação; mantenha `domain.*` puro sem `net.minecraft`; tickets de chunk apenas temporários. Antes de concluir: `.\gradlew.bat clean build --console=plain`, ler `build/test-results/test/TEST-*.xml` e `logs/latest.log`, atualizar `LESSONS.md`, fazer bump de `mod_version` se é entrega do mod, e `git commit` + `git push origin main` com `git status` limpo. Responda em português.»

### 12.4 Modelo mínimo de `AGENTS.md` reutilizável
```markdown
# AGENTS.md — <Nome do Mod>

## Alvo fixo (NÃO alterar sem aprovação explícita)
- Minecraft: 1.20.1 | Forge: 1.20.1-47.4.32 | JDK: 17 | Gradle wrapper: 8.8
- ForgeGradle: 6.0.36 + fg.deobf(...) | Mapeamento: official 1.20.1
- Pacote / modid: com.exemplo.meumod / meumod
- Dependências (mesmas versões em build.gradle e mods.toml): <lista pinada>

## Comandos obrigatórios
- Compilar + testes: .\gradlew.bat clean build --console=plain
- Apenas testes puros: .\gradlew.bat test --info
- Cliente / servidor de teste: .\gradlew.bat runClient / runServer
- Sempre ler build/test-results/test/*.xml e logs/latest.log completos antes de pedir correção.

## Proibições
- PROIBIDO modificar/descompilar/reempacotar JARs de terceiros.
- PROIBIDO inventar assinaturas de API (verificar com javap no JAR mapeado; PARAR e pedir referência se não verificado).
- PROIBIDO mover itens fora do serviço transacional único (write-ahead durável antes da mutação).
- PROIBIDO gravar ItemStack em SavedData sem manifesto/write-ahead e reconciliação no boot.
- PROIBIDO editar .dat de save à mão (curas só por código idempotente).
- PROIBIDO tickets de chunk permanentes; sempre temporários e libertados.
- PROIBIDO misturar lógica de mundo em domain.* (puro, sem net.minecraft).

## Contratos entre módulos
- domain.*: regras puras testáveis por JUnit.
- storage.*: SavedData + NBT + write-ahead por dimensão + reconciliação.
- logistics.*: máquina de estados, rota, agendamento por tick.
- integration.*: adaptadores da API do mod base.
- gui.* / network.* / command.*: nunca tocam inventário diretamente.

## Git / GitHub — obrigatório após toda alteração
- Origin: <url>, branch main. Bump mod_version em cada entrega do mod.
- Validar → atualizar LESSONS.md → instalar JAR (apagando o anterior; checar javaw) → git add/commit/push origin main → confirmar git status limpo.
```

---

**Fim do guia.** Para aplicar noutro projeto, copie esta pasta inteira (`GUIA_REUTILIZAVEL.md`, `png_ascii.py`, `nbt_dump.py`) e adapte §1 e §12.4 às versões do novo projeto.
