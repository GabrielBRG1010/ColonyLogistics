# API_CONTRACT.md — Fase 1 (MVP)

## Versões verificadas
Minecraft 1.20.1 / Forge 47.4.32 / MineColonies 1.20.1-1.1.1318 (`version/main` == `v1.20.1-1.1.1318-snapshot` para as classes abaixo).

## Classes reais da API usadas na Fase 1
- `com.minecolonies.api.IMinecoloniesAPI` → `getInstance()`, `getColonyManager()`, `getEventBus()`
- `com.minecolonies.api.colony.IColonyManager` → `getColonies(Level)`, `getColonyByWorld(int, Level)`, `getColonyByDimension(int, ResourceKey<Level>)`, `getColonyViews(Level)`
- `com.minecolonies.api.colony.IColony` → `getID()`, `getName()`, `getDimension()`, `getWorld()`, `getCitizenManager()`, `getServerBuildingManager()`, `getWayPoints()`, `addWayPoint(BlockPos, BlockState)`
- `com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse` → `getTileEntity()`
- `com.minecolonies.api.tileentities.AbstractTileEntityWareHouse` → `hasMatchingItemStackInWarehouse(ItemStack, int, boolean)`, `getMatchingItemStacksInWarehouse(Predicate<ItemStack>)`
- `com.minecolonies.api.colony.buildings.IBuilding` → `getHandlers()` (`List<IItemHandler>`)
- `com.minecolonies.api.colony.managers.interfaces.IRegisteredStructureManager` → `getWareHouses()`
- `com.minecolonies.api.colony.managers.interfaces.ICitizenManager` → `getCitizens()` (`getJoblessCitizen()` existe na API, mas é proibido para transporte)
- `com.minecolonies.api.colony.ICitizenData` → `getJob()`, `getEntity()`, `getId()` e `getColony()` (este último herdado de `com.minecolonies.api.colony.ICitizen`). **`getId()` é sequencial por colônia** (`CitizenManager.topCitizenId` por colônia): a identidade de um estafeta é sempre `(colonyId, citizenId)`.
- `com.minecolonies.api.entity.citizen.AbstractEntityCitizen` → `getNavigation()` (retorna `AbstractAdvancedPathNavigate`), `getCitizenData()`, `getInventoryCitizen()`, `getCitizenColonyHandler()` → `ICitizenColonyHandler.getColonyId()`
- `com.minecolonies.api.entity.pathfinding.IMinecoloniesNavigator` → `setPathJob(AbstractPathJob, BlockPos, double, boolean)`, `getPathResult()`
- `com.minecolonies.core.entity.pathfinding.navigation.AbstractAdvancedPathNavigate` → `stop()` (zera `pathResult`/marca `CANCELLED`), `isDone()`, `getPathingOptions()`
- `com.minecolonies.core.entity.pathfinding.pathjobs.PathJobMoveToLocation` → `new PathJobMoveToLocation(Level, BlockPos, BlockPos, int, Mob)`, `static isJobFor(PathJob, BlockPos)`
- `com.minecolonies.api.util.WorldUtil` → `isBlockLoaded(LevelAccessor, BlockPos)`, `isEntityBlockLoaded(LevelAccessor, BlockPos)`
- `com.minecolonies.api.items.ModTags` → `pathingBlocks` (`minecolonies:pathblocks`)
- `com.minecolonies.api.eventbus.events.colony.citizens.CitizenDiedModEvent` → `getCitizen()`, **`getDamageSource()`** (não `getSource()`)

## Contrato de domínio (sem dependências Minecraft)
- `DeliveryKind`: `SEND`, `PICKUP`
- `DeliveryState`: `PREPARING`, `OUTBOUND`, `PICKUP_TRAVEL`, `DELIVERING`, `RETURNING`, `RECOVERABLE`, `DONE`, `CANCELLED`, `FAILED`
- `DeliveryManifest`: `id(UUID)`, `kind`, `originColonyId`, `destColonyId`, `dimension`, `cargo(List<CargoEntry>)`, `state`, `transportModeId`, `courierCitizenId`, `courierEntityId`, `waypoints(List<RoutePoint>)`, `activeLegIndex`, `createdAt`, `updatedAt`, `lastProgressTick`, `deathPos`, `lastError`
- `CargoEntry`: `itemId(String)`, `count(int)`, `nbtBase64(String)` (serialização determinística para domínio puro; conversão `ItemStack` ↔ `CargoEntry` em `storage.ManifestSerializer`)
- `DeliveryStateMachine`: transições válidas idempotentes; `onCourierDeath` → `RECOVERABLE`; `cancel` → `CANCELLED` apenas antes da entrega final
- `CargoLedger`: único serviço autorizado a mover itens; write-ahead manifesto antes de extrair; rollback atômico em falha; reconciliação no boot por comparação manifesto vs. contêineres físicos
- `RoutePlan`: sequência `[origem, wp1..wpN, destino, origem]` com `nextTarget(state, legIndex)`

## Decisões aprovadas pelo usuário
- `onCourierDeath = STASH_IN_ORIGIN_WAREHOUSE` (carga volta ao inventário da Warehouse de origem via reconciliação, sem drop livre)
- `unloadedBehavior = SIMULATED_ADVANCE` (sem ticket de chunk permanente; avança por tempo/distância e adia mutação de TE até carregar)

## Pontos reservados do A1 — resolvidos por `javap` no jar deobfuscado exato
1. **`IBuilding.getHandlers()`**: retorna `List<IItemHandler>` com inventários de trabalhadores + capability do TE do prédio, **não** os racks. A Warehouse guarda itens em `TileEntityRack`:
   - `AbstractTileEntityWareHouse.getMatchingItemStacksInWarehouse(Predicate<ItemStack>)` → `List<Tuple<ItemStack, BlockPos>>` (stack + posição do rack).
   - `TileEntityWareHouse.getRackForStack(ItemStack)` → `BlockEntity` do rack onde a pilha cabe.
   - `AbstractTileEntityRack.getInventory()` → `IItemHandlerModifiable` (inserção/extração).
2. **Pathfinding**: `AbstractEntityCitizen.getNavigation()` retorna `AbstractAdvancedPathNavigate`; a implementação `MinecoloniesAdvancedPathNavigate` implementa `IMinecoloniesNavigator`. Bônus sobre `minecolonies:pathblocks` (`ModTags.pathingBlocks`) via `PathingOptions.withOnPathCost(double)` aplicado em `AbstractPathJob.setPathingOptions(...)`. Fase 1 usa `PathJobMoveToLocation(Level, BlockPos, BlockPos, int, Mob)`.
3. **Evento de morte**: `CitizenDiedModEvent extends AbstractCitizenModEvent` → `getCitizen()` retorna `ICitizen`, `getDamageSource()` retorna `DamageSource`.
4. **Injeção de `BuildingEntry.ModuleProducer` na Warehouse**: implementada (ver seção "Patch pós-Fase 1" abaixo), com ciclo de vida confirmado em `BuildingDataManager`, `BuildingEntry`, `AbstractBuilding` e `AbstractBuildingView`.

## Correções obrigatórias da revisão A3 (aplicadas na fatia 2)
- Write-ahead gravado atomicamente em `colonylogistics_writeahead.dat` na pasta `data/` **da dimensão do manifesto** (mesma pasta do `DimensionDataStorage` daquele `ServerChunkCache`: Overworld `<mundo>/data/`, Nether `<mundo>/DIM-1/data/`, End `<mundo>/DIM1/data/`) **antes** de qualquer mutação física; contém estado `before` + `after` + dimensão + posição (`originPos`, `destPos`).
- `reconcileOnBoot` decide commit vs. rollback por **localização física exata** (dimensão + contêiner + posição + carga), nunca por contagem plana; chunk descarregado é `UNKNOWN`, nunca "vazio".
- `PendingPhysicalMutation` persistida antes do `commit` para mutações de TE adiadas (`SIMULATED_ADVANCE`), liberada somente após confirmação no chunk carregado.
- `ManifestSerializer.toItemStacks` subdivide contagens pelo `maxStackSize` do item; NBT canonicalizado antes do Base64; `itemId`/NBT validados no load.
- Manifesto validado contra a dimensão do `ServerLevel` no load; UUIDs duplicados vão para quarentena; `commit` valida conservação de carga entre `before`/`after`.

## Correção A3 (fatia 3b) — custódia `WITH_COURIER` em escrow durável
- **Achado de bytecode em `EntityCitizen.die()`** (jar deobfuscado `minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar`): `InventoryUtils.dropItemHandler(citizenData.getInventory(), ...)` (~offset 300) e `removeCivilian` (~535) executam **antes** de `EventBus.post(new CitizenDiedModEvent(...))` (~632). Portanto nenhum item de manifesto pode residir em `InventoryCitizen`.
- **Invariante**: `WITH_COURIER` ⇒ carga integral em `DeliverySavedData.escrow[manifestId]` (NBT em `TAG_ESCROW`, atrelado ao UUID do manifesto, sem dependência de chunk/entidade). Qualquer outra custódia ⇒ escrow vazio. O colono continua fazendo o trajeto manualmente, sem carregar `ItemStack`.
- `WriteAheadSpec` grava `beforeEscrow`/`afterEscrow` no `colonylogistics_writeahead.dat` da pasta `data/` da dimensão; `commit` aplica `afterEscrow` e `rollback` aplica `beforeEscrow`. Ambos persistem o `SavedData` principal **antes** de remover o arquivo durável (reconciliação idempotente se o processo cair nessa janela).
- `releaseEscrowTo` insere fisicamente na Warehouse **antes** de o commit limpar o escrow: nunca há janela sem carga nem duplicação.
- `observeFor` observa sempre origem, destino e `COURIER` (escrow durável, sempre `known`); `reconcileOnBoot` usa `withEscrow(snapshots, dim, writeAhead.beforeEscrow()/afterEscrow+inFlight)` para decidir commit/rollback sem ambiguidade mesmo quando a carga está no escrow e na Warehouse ao mesmo tempo.
- `transact` não reinsere carga no `catch`: a mutação física reverte a si própria e o rollback restaura o escrow do WA, eliminando risco de duplicação.

## Patch pós-Fase 1 — aba Warehouse + estafeta exclusivo + histórico + correção de travamento (verificado por `javap`/bytecode)

### Aba nativa Warehouse (BlockUI/MineColonies)
- **Registro**: `WarehouseLogisticsRegistry.register()` é executado via **`event.enqueueWork(...)` no `FMLCommonSetupEvent`** (nunca direto na thread paralela: `ModuleProducer.ALL_MODULES` é `HashMap` e a lista de producers da Warehouse não é thread-safe).
  - Chave: `colonylogistics_warehouse`. Cria `new BuildingEntry.ModuleProducer<>("colonylogistics_warehouse", WarehouseLogisticsModule::new, () -> WarehouseLogisticsModuleView::new)` e adiciona em `ModBuildings.wareHouse.get().getModuleProducers()` (idempotente por `key`).
  - `ModuleProducer` atribui `id = ++runtimeIdGenerator` no construtor e se registra em `ALL_MODULES`. Antes de alocá-lo, `WarehouseLogisticsRegistry` toca `BuildingModules.WAREHOUSE_OPTIONS` (força `<clinit>` de `BuildingModules` e `ModBuildings.wareHouse.get()`), garantindo que todos os módulos nativos já consumiram seus `runtimeID`s na mesma ordem em cliente e servidor.
- **Ciclo de vida em Warehouses existentes e novas (confirmado em bytecode)**:
  - `BuildingDataManager.createFrom` (NBT e novo) chama `BuildingEntry.produceBuilding(pos, colony)`, que instancia o `IBuilding` via producer do bloco, percorre `getModuleProducers()` e registra cada módulo (`setProducer`, `setBuilding`, `registerModule`).
  - `registerModule` em `AbstractBuilding` ignora/loga `runtimeID` duplicado. Nosso `WarehouseLogisticsModule extends AbstractBuildingModule` é stateless; `IBuildingModule.serializeToView` default não grava bytes e `WarehouseLogisticsModuleView.deserialize` não lê bytes (simétrico).
  - No cliente, `BuildingEntry.produceBuildingView` registra views dos `ModuleProducer` com `hasView()` (`viewProducer != null`); `ModuleProducer` também alimenta `ALL_MODULES`/`getRuntimeID()` para reconstrução por `runtimeID` em `AbstractBuildingView.deserialize` (que faz `moduleViews.get(runtimeID)` e aborta a leitura com log de erro se a view não estiver presente — por isso `hasView()` e simetria de `serializeToView`/`deserialize` são obrigatórios).
- **Abertura e abas**: `BuildingWareHouse$View.getWindow()` retorna `WindowHutMinPlaceholder` → `AbstractBuildingMainWindow` → `AbstractBuildingWindow` → `AbstractBuildingWindow` tem `shouldRenderDefaultSidebar() == true`, então `TabsWindowModule` lista `getAllModuleViews()` filtrados por `isPageVisible()` e abre a aba chamando `moduleView.getWindow().open()`.
- **View**: `WarehouseLogisticsModuleView extends AbstractBuildingModuleView`: `isPageVisible() = true`, `getIconResourceLocation() = colonylogistics:textures/gui/modules/warehouse_logistics.png` (PNG 20×20 existente), `getDesc() = Component.translatable("com.pontozerus.colonylogistics.gui.tab")`, `getWindow() = new WindowWarehouseLogistics(this)`.
- **Layout XML**: `WindowWarehouseLogistics.LAYOUT = ResourceLocation.tryBuild("colonylogistics", "gui/layouthuts/layoutwarehouselogistics.xml")`, arquivo em `src/main/resources/assets/colonylogistics/gui/layouthuts/layoutwarehouselogistics.xml`.
  - O prefixo **`gui/`** no path do `ResourceLocation` é obrigatório (confirmado em bytecode do `com.ldtteam.blockui.Loader`): `Loader.prepare` chama `resourceManager.listResources("gui", rl -> rl.getPath().endsWith(".xml"))` e guarda cada `PaneParams` num `Map<ResourceLocation, PaneParams>` cuja chave é o `ResourceLocation` retornado por `listResources` — ou seja, com path `gui/...` (o arquivo físico está em `assets/<namespace>/gui/...`). Se `LAYOUT` for `"layouthuts/..."` (sem `gui/`), a chave não bate com o cache do `Loader` e o layout não é encontrado. Janelas nativas confirmam o padrão: `WindowHutMinPlaceholder` passa literalmente `"gui/layouthuts/layouthutpageactionsmin.xml"`.
  - `WindowWarehouseLogistics extends AbstractModuleWindow` (`super(moduleView, LAYOUT)`), registra botões `send`, `pickup`, `refresh`, `close` cujos IDs batem com o XML; `AbstractWindowSkeleton` sem `pages` (`switchView == null`) é seguro.
  - Tags/atributos confirmados no BlockUI `1.0.193` e nos XMLs do MineColonies: `<image>`, `<text>`, `<input maxlength="...">`, `<button source label color>`, `<list emptytext emptycolor="black">` com template `<box size="100% 17" linewidth="1">`. Texturas `builder_paper.png`, `builder_button_medium.png`, `builder_button_very_small.png` (`textures/gui/builderhut/`) e `button_x.png` (`textures/gui/`) existem no jar do MineColonies. Chaves de lang `com.pontozerus.colonylogistics.gui.*` existem em `pt_br.json`, `pt_pt.json` e `en_us.json` (UTF-8 sem BOM).
- **`pack.mcmeta` na raiz do JAR (obrigatório desde 0.1.2)**: `src/main/resources/pack.mcmeta` com `{"pack": {"pack_format": 15, "description": "Colony Logistics resources"}}`. Sem ele, `Pack.readPackInfo` (`net.minecraft.server.packs.repository.Pack`) retorna `null` (`getMetadataSection(PackMetadataSection.TYPE) == null`) e loga `Missing metadata in pack mod:colonylogistics`; o `clientPackFinder` do `ClientModLoader` e o `ResourcePackLoader` então **pulam a inclusão do pack do mod em `mod_resources`**, tornando o PNG do ícone (`FileNotFoundException`) e o XML (`Gui at "..." was not found!` em `Loader`) invisíveis para o `ReloadableResourceManager` mesmo estando dentro do JAR. `readPackInfo` lê `pack_format` apenas como inteiro (não rejeita 15 para recursos/data). O `processResources` copia `pack.mcmeta` intacto para a raiz do JAR (só `META-INF/mods.toml` passa por `expand`).
  - Abrir a aba passa por `OpenGuiWindowTriggerMessage` no servidor, que apenas dispara o trigger de advancement nativo do MineColonies (inofensivo para o módulo).

### Rede (`colonylogistics:main`, protocolo `"1"`)
- `ColonyLogisticsNetwork.register()` no `FMLCommonSetupEvent`:
  - id `0` `CourierHighlightMessage` (`PLAY_TO_CLIENT`): contém **somente `int entityId`**. Handler S2C executa em `enqueueWork` + `DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)` isolado em classe aninhada (`ClientAction`) para nunca carregar classe client-only em servidor dedicado.
  - id `1` `WarehouseActionMessage` (`PLAY_TO_SERVER`): `action` é **`SEND` | `PICKUP` | `CANCEL` | `REFRESH`** (não `REQUEST`), campos `colonyId, warehousePos, action, itemId, count, peerColonyId, manifestId`. Validações no servidor:
    - `warehousePos` não nulo, `colony` existe e está na mesma dimensão do jogador (`level = player.serverLevel()`), `warehousePos` bate com `wh.getPosition()` de algum `wh` em `colony.getServerBuildingManager().getWareHouses()`;
    - distância do jogador ao centro da Warehouse (`warehousePos` + 0,5): `player.distanceToSqr(...) <= MAX_INTERACTION_DISTANCE_SQR` (`100.0D`), ou seja, distância euclidiana ≤ 10 blocos;
    - `CANCEL`: manifesto existe no manager da dimensão e `originColonyId == msg.colonyId || destColonyId == msg.colonyId`;
    - `SEND`/`PICKUP`: `peerColonyId != colonyId`, parceiro existe na mesma dimensão, item existe em `BuiltInRegistries.ITEM` e não é `AIR`, `1 <= count <= 512`; chama `DeliveryManager.createSend`/`createPickup` (que usam exclusivamente `transact`/`CargoLedger`); nunca acessa inventário diretamente.
  - id `2` `WarehouseSnapshotMessage` (`PLAY_TO_CLIENT`): ativos + histórico filtrados por colônia e `status` da última ação exibido **somente na aba**. `WindowWarehouseLogistics.onOpened()` define `activeWindow` e envia `REFRESH`; `onClosed()` limpa `activeWindow`. Handlers S2C também usam `DistExecutor`.

### Histórico durável
- `DeliveryHistoryEntry` (domínio puro, sem `ItemStack`) + `HistorySerializer`; `TAG_HISTORY` em `DeliverySavedData` (idempotente, máx. 250). Gravado só em entrega real confirmada (`deliverToDestination`, `completePickupReturn`, `recoverPickupToOriginAfterDeath` e conclusão pendente de `OP_RETURN_PICKUP_TO_ORIGIN`).
- `DeliveryHistoryEntry.involves(colonyId)` filtra histórico da colônia; `directionFor(colonyId)` (`ENVIADO`/`RECEBIDO`) e `peerColonyFor(colonyId)` são usados na aba, junto com item, quantidade e horário.

### Estafeta exclusivo, identidade `(colonyId, citizenId)` e suspensão de IA
- **Seleção**: `CourierSelection` só escolhe `ICitizenData` com `getJob() != null`, `getJobRegistryEntry() != null` e `ModJobs.DELIVERY_ID.equals(getKey())`, nunca `getJoblessCitizen()`.
  - Exclui `occupiedCourierIds(originColonyId, ignoreManifestId)` — `citizenId`s de manifestos não terminais **da mesma colônia de origem** (exceto o manifesto atual). Filtrar por colônia evita que o `citizenId` 1 de outra colônia bloqueie indevidamente um Deliveryman livre.
  - Estafetas são escolhidos sempre na **colônia de origem** (`handlePreparing`, `createSend`, `createPickup`, `reassignReturningCourier`); `findCitizen` usa `(m.getOriginColonyId(), m.getCourierCitizenId())`.
- **Por que `(colonyId, citizenId)` é obrigatório**: `CitizenManager` mantém `topCitizenId` por colônia (IDs 1, 2, 3... em cada colônia). Por isso:
  - `CourierAiSuspension.ORIGINAL_AI` é `Map<String, SavedAi>` chaveado por `colonyId + ":" + citizenId` (`colonyId` via `citizen.getColony().getID()`, fallback `entity.getCitizenColonyHandler().getColonyId()`). Antes, `ORIGINAL_AI` por `citizen.getId()` sobrescrevia/removia IA salva de estafeta de outra colônia.
  - `DeliveryManager.isActiveCourier(colonyId, citizenId)` filtra `m.getOriginColonyId() == colonyId && m.getCourierCitizenId() == citizenId`.
  - `DeliveryManager.onCourierDeath(originColonyId, citizenId, deathPos)` **primeiro** procura `findByCourier(originColonyId, citizenId)` (manifesto não terminal com aquele `originColonyId` + `courierCitizenId`) e retorna sem efeito se não encontrar; **só depois** de confirmar chama `CourierAiSuspension.forget(originColonyId, citizenId)` e `clearTracking(manifestId)`. Assim a morte de qualquer outro cidadão da colônia com `citizenId` coincidente nunca mata o manifesto alheio nem apaga IA salva.
  - `ModEventBridge` passa `colony.getID()` de `event.getCitizen().getColony()` em `onCitizenDied`, e `data.getColony()` (fallback `citizenEntity.getCitizenColonyHandler().getColonyId()`) em `onLivingDamage`.
- **Suspensão de IA (`CourierAiSuspension`)**:
  - Precondições de `suspend(citizen)`: `citizen != null`, entidade presente e **não** `isDeadOrDying()`, `job instanceof JobDeliveryman`, `workBuilding instanceof AbstractBuilding` (precondição do construtor de `AbstractEntityAIBasic`, que caso contrário chama `setJob(null)`).
  - `TransportWorkerAI extends com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic<JobDeliveryman, AbstractBuilding>` (`tick()` noop, `canGoIdle()` herdado confirmado em bytecode retornando `false` — `iconst_0; ireturn` — e `getExpectedBuildingClass() = AbstractBuilding.class`) — não `AbstractAISkeleton`. Estende `AbstractEntityAIBasic` porque há casts nativos sem guarda (`EntityCitizen.interact`, `CitizenAI`, `AbstractJob.getWorkerAI`).
  - Constrói `TransportWorkerAI` **antes** de tocar no `ICitizenJobHandler`; salva `SavedAi(entityId, ai)` somente se `current != null` (se `current` já era `TransportWorkerAI`, retorna `true` idempotente sem sobrescrever o `SavedAi` original).
  - `restore(citizen)` remove `SavedAi` do mapa e retorna se entidade ausente/morrendo ou `job == null`. Se `handler.getWorkAI()` não é `TransportWorkerAI`, retorna. Caso contrário: mesma entidade (`saved.entityId() == currentEntityId`) → `setWorkAI(saved.ai())`; entidade recriada com `workBuilding instanceof AbstractBuilding` → `citizen.getJob().createAI()`; sem building válido → `setWorkAI(null)`; em seguida `job.resetAI()`. `catch` faz melhor esforço para nunca deixar `TransportWorkerAI` preso (`setWorkAI(null)` se ainda for `TransportWorkerAI`).
  - `suspendCourier` em `DeliveryManager` envia `CourierHighlightMessage` **somente quando `CourierAiSuspension.suspend` retorna `true`** (e entidade presente).

### Destaque 4,3 s
- Client-only `CourierHighlightClient`: `ClientTickEvent` + `System.nanoTime()`, `HIGHLIGHT_NANOS = 4_300_000_000L`, aplica `Entity.setGlowingTag` na entidade (e desliga ao expirar), isolado via `DistExecutor` em `ColonyLogisticsMod` (`ClientSetup`). Não usa `HighlightManager` do MineColonies (que arredonda para ticks).

### Pathfinding nativo e `setPathJob` (salvaguardas de `NavigationBridge`)
Bytecode de `IMinecoloniesNavigator.setPathJob` (`MinecoloniesAdvancedPathNavigate`) mostra dois comportamentos perigosos que `NavigationBridge` evita obrigatoriamente:
1. **`discard()` (sumiço do colono!)**: se o chunk do `dest` novo **e** o chunk do `oldJob.getDestination()` estiverem descarregados, o método executa `ourEntity.discard()`. Por isso `resolveDispatchTarget(level, start, targetPos)` **só devolve posição em chunk carregado** (`WorldUtil.isBlockLoaded`, status FULL) — nunca chama `setPathJob` com alvo em chunk descarregado; se nenhum ponto do segmento estiver carregado, retorna `false` sem despachar.
2. **Teleporte para casa + pausa**: se `start.distSqr(destination) > 810000` (> 900 blocos), o nativo teleporta o cidadão para casa e pausa a IA por 6000 ticks. Por isso pernas são fatiadas em **`≤ 700.0` blocos** (`MAX_NATIVE_LEG_DISTANCE = 700.0D`): tenta o `targetPos` real se `distSqr ≤ 700²` e chunk carregado; senão percorre o segmento `start→target` de `tMax` a `0` em 25 passos até achar ponto `≤ 700` blocos em chunk carregado.

Demais regras de `NavigationBridge.dispatchTo`:
- `entity.getNavigation()` já retorna `AbstractAdvancedPathNavigate` (`final AbstractAdvancedPathNavigate nav = entity.getNavigation(); if (nav == null || !(nav instanceof IMinecoloniesNavigator mcNav)) return false;` — não redeclarar `getNavigation()` como tipo mais específico).
- **Dedup**: não chama `setPathJob` se já há `PathResult` ativo (`IN_PROGRESS_COMPUTING`, `CALCULATION_COMPLETE`, ou `IN_PROGRESS_FOLLOWING`/`COMPLETE` com `!nav.isDone()`, não cancelado) cujo job é `PathJobMoveToLocation` para `destination`/`targetPos` (`isJobFor`) **ou** cujo destino (`IDestinationPathJob.getDestination()`) já está à frente no segmento (`isAheadOnSegment` com tolerância lateral `crossSq/lenSq ≤ 16`).
- `PathingOptions`: `new PathingOptions()`, `options.importFrom(nav.getPathingOptions())` se não nulo (preserva portas/nado/etc.), `options.withOnPathCost(onPathCost)`, `job.setPathingOptions(options)`, depois `mcNav.setPathJob(job, destination, 1.0D, true)`.
- `NavigationBridge.stop(citizen)`: chama `e.getNavigation().stop()` (que seta `CANCELLED` e zera `pathResult`, permitindo novo `setPathJob` imediato no retry de stuck). Em `Entity.getNavigation()` nulo ou falha, captura `RuntimeException` sem propagar.
- `isEntityTicking(citizen)` usa `WorldUtil.isEntityBlockLoaded(e.level(), e.blockPosition())` (chunk entity-ticking).

### Ticks, `SIMULATED_ADVANCE`, stuck real e isolamento por dimensão
- **Escopo do `DeliveryManager` e `DeliverySavedData`**: um `DeliveryManager` por dimensão (`INSTANCES` por `dimensionKey(level)`), criado/tickado em `ColonyLogisticsMod` sobre `server.getAllLevels()` (Overworld, Nether, End e dimensões carregadas).
  - `DeliverySavedData` usa `level.getDataStorage()`, que retorna `getChunkSource().getDataStorage()` — e o `ServerChunkCache` cria **um `DimensionDataStorage` próprio por dimensão** em `DimensionType.getStorageFolder(dimension, levelDir)/data` (Overworld `<mundo>/data`, Nether `<mundo>/DIM-1/data`, End `<mundo>/DIM1/data`). Logo o cache por `NAME` não colide entre dimensões.
  - **Correção aplicada (WA compartilhado)**: antes `durablePath()` usava `server.getWorldPath(LevelResource.ROOT)/data/colonylogistics_writeahead.dat` — `getWorldPath` resolve contra o `levelDirectory` raiz para **todas** as dimensões, fazendo Nether/End sobrescreverem, lerem ou apagarem o WA do Overworld (podendo suspender o tick alheio indefinidamente em "write-ahead pendente" ou reconciliar WA contra manifests de outra dimensão).
    - **Solução**: `durablePath()` usa `DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT)).normalize().resolve("data").resolve(WA_FILENAME)` — exatamente a pasta `data/` do `DimensionDataStorage` daquela dimensão (para Overworld o caminho permanece `<mundo>/data/colonylogistics_writeahead.dat`).
    - Defesas adicionais em `DeliverySavedData`: `isWriteAheadForCurrentDimension` confere `before`/`after.getDimension() == currentDimension` ao ler `TAG_WRITE_AHEAD` e o arquivo dedicado (WA de outra dimensão não entra em `writeAhead` nem trava o tick local; em `TAG_WRITE_AHEAD` vai para quarentena). `PendingPhysicalMutation` órfã (sem manifesto carregado após quarentena) ou de outra dimensão também vai para quarentena no `deserialize`, evitando `bootIssues` permanente. `flushMain()` usa `level.getDataStorage().save()` (salva apenas os `SavedData` daquela dimensão).
  - `requireColony`/`originPosFor`/`destPosFor` exigem `colony.getDimension().location().equals(level.dimension().location())`; `tickManifest` só consulta `ColonyAccess.find(level, colonyId)` em colônias da própria dimensão (`getColonyByWorld` usa a capability `COLONY_MANAGER_CAP` daquele `Level`).
- **`SIMULATED_ADVANCE` e `arrived`**: se `reached` físico for falso e a entidade estiver presente num chunk **entity-ticking**, nunca simula por cima do caminhamento real (limpa progresso simulado e retorna `false`). Se entidade ausente ou em chunk não entity-ticking e `ChunkPolicy.simulateUnloaded()` (`unloadedBehavior = SIMULATED_ADVANCE`), avança `mode.simulatedBlocksPerTick()` a partir de `simulationStartPoint` (posição real atual → `lastKnownPos` → `m.getDeathPos()` → `originPos`, nunca distância artificial zero forçada).
- **Stuck real (`redispatchIfNeeded`)**: só conta ausência de deslocamento quando entidade presente, ticking (`isEntityTicking`) **e** alvo em chunk carregado (`isTargetChunkLoaded`). Âncora de deslocamento `MOVE_ANCHOR_DIST_SQR = 1.5²`: se `pos.distanceToSqr(anchor) >= 1.5²` (ou âncora nula), atualiza `lastKnownPos`/`lastMoveTick` e zera `stuckRetries`. Se `now - lastMoveTick > STUCK_TICKS` (1200 ticks = 60 s): incrementa `stuckRetries` e loga diagnóstico (`pathResult`, escrow, pos, alvo). Antes de 3 retries chama `NavigationBridge.stop()` e re-despacha; em `retries >= 3` chama `markRecoverableWithoutCourier` (nunca `onCourierDeath` falso). Sem entidade ticking ou alvo descarregado: nunca conta stuck, atualiza `lastDispatchTick` e avança segmentos carregados quando aplicável.
- **Recuperação sem morte (`markRecoverableWithoutCourier`)**:
  - Sempre chama `restoreCourierById(m)` antes de desvincular (nunca deixa IA noop presa num colono vivo).
  - `DELIVERED_TO_TARGET` → `RETURNING`; `RELEASED` → `CANCELLED`; demais custódias `!= WITH_COURIER` (ex.: `CLAIMED_AT_DESTINATION` no PICKUP) → `RECOVERABLE` (vai para `PREPARING` em `handleRecoverable` e reescala outro estafeta).
  - `WITH_COURIER` (escrow durável): se PICKUP em `RETURNING` → conclui `DONE` entregando escrow à origem (ou pendência `OP_RETURN_PICKUP_TO_ORIGIN` se origem descarregada, limpando courier e mantendo custódia `WITH_COURIER`); demais → devolve escrow à origem (`stashCourierCargo` com custódia `RETURNED_TO_SOURCE`) ou registra pendência `OP_STASH_ORIGIN` com custódia `WITH_COURIER` (resolvida por `completePendingIfLoaded` antes do `switch` de estados assim que o chunk da origem carregar, por isso não trava em `handleRecoverable`). `RECOVERABLE` não é terminal.
  - Entidades em `isDeadOrDying()` não são suspensas nem aceitas por `activeCourier` (retorna `null` → `markRecoverableWithoutCourier` / `reassignReturningCourier`); se `CitizenDiedModEvent` chegar depois para o colono antigo, `findByCourier` já não casa o novo `courierCitizenId` e o evento tardio é ignorado com segurança.
- **Custódia em `handlePreparing`**: aceita `HELD_AT_ORIGIN` (SEND reservado) e `RETURNED_TO_SOURCE` (devolvida após falha/morte) via `transitToCourier` (`OP_DISPATCH_TO_COURIER`, extrai da Warehouse de origem para escrow e `courier(...)`, custódia `WITH_COURIER`); `CLAIMED_AT_DESTINATION` (PICKUP) usa `OP_DISPATCH_PICKUP` com mutação física vazia. Em falha/cancelamento sempre `clearTracking` e `restoreCourier`/`restoreCourierById` (rollback de IA em catch).

### Proteção de dano (`ModEventBridge` — `LivingDamageEvent`)
- Só considera `AbstractEntityCitizen` em `ServerLevel` com `CourierSelection.isDeliveryman(data)` e `DamageSource != null`.
- `protectedCourier` = `DeliveryManager.get(level).isActiveCourier(colonyId, data.getId()) || CourierAiSuspension.isSuspended(data)`. Se não protegido, não cancela (apenas loga `STUCK_DAMAGE` em Deliveryman não alocado para diagnóstico).
- Para protegido: cancela (`event.setCanceled(true)`) se `source.is(DamageSourceKeys.STUCK_DAMAGE)` (**qualquer dificuldade**) **ou** `level.getDifficulty() == Difficulty.PEACEFUL && !(source.getEntity() instanceof Player)`. Ataques de jogador e dano PvP normal fora desses casos não são cancelados pelo mod.
- Nota: `Difficulty` correto é `net.minecraft.world.Difficulty` (não `net.minecraft.world.level.Difficulty`).

### Comandos e avisos de build
- `/entrega` permanece para admin/teste (criar/cancelar) mas responde no chat apenas com a dica para abrir a aba da Warehouse (`HINT`); detalhes e erros ficam no log (`.error` com stack trace no `/entrega`).
- **Avisos de build conhecidos (não bloqueantes)**: depreciação `[removal] FMLJavaModLoadingContext.get()` em `ColonyLogisticsMod.java` e `ModLoadingContext.get()` em `ColonyLogisticsConfig.java` (API removida só em versões futuras do Forge 1.20.x).

## 0.1.2 — Reconciliação de write-ahead sem suspensão global de tick e sem falsos positivos de chunk
- **Ordem obrigatória em `DeliverySavedData.commit` / `rollback`**:
  1. Atualizar `manifests`/`ledger`/`escrow` em memória a partir do estado alvo;
  2. **`writeAhead = null` ANTES de persistir**;
  3. `setDirty(); flushMain();` (grava `colonylogistics_deliveries.dat` já sem `TAG_WRITE_AHEAD` e com estado `after`/`before`);
  4. `deleteDurableWriteAhead()` (apaga `colonylogistics_writeahead.dat` por último).
  Assim, uma queda entre (3) e (4) deixa no máximo o arquivo dedicado sobressalente — nunca o SavedData principal com `after` + `TAG_WRITE_AHEAD` antigo. Se o arquivo dedicado sobreviver, o boot usa `alreadyCommitted` para commit idempotente.
- **`WriteAheadSpec` e acesso**: `DeliverySavedData.getPendingWriteAhead()` e `getPendingWriteAheadManifestId()` expõem o WA corrente sem mutá-lo.
- **Política pura `domain.WriteAheadPolicy`** (sem `net.minecraft` nem `SavedData`, provada por JUnit):
  - `Action { COMMIT, ROLLBACK, RECOVER_IN_FLIGHT, KEEP_PENDING }`.
  - `alreadyCommitted` (manifesto persistido `.equals(spec.after())`, ledger persistido `.equals(spec.afterLedger())` e `escrow` persistido igual a `afterEscrow` — ou `merge(afterEscrow, inFlight)` se `inFlight` não vazio — e `inFlight` vazio na regra pura) → `COMMIT` idempotente, independente de chunks. Cura WAs órfãos gravados pela `0.1.1` cujo `after` já estava no disco.
  - Operações não físicas conhecidas (7): `CREATE_RESERVE`, `CREATE_CLAIM`, `DISPATCH_PICKUP`, `CLEAR_COURIER`, `RECOVER_REASSIGN`, `COMPLETE_DONE`, `CANCEL_RELEASE`. Só são tratadas como não físicas se `op` estiver no conjunto **E** `inFlight.isEmpty()` **E** `merge(beforeEscrow).equals(merge(afterEscrow))` (`isNonPhysicalMutation`). Nesse caso → `COMMIT` mesmo com `anyUnknown = true`, `before == null` ou `matchesBefore == matchesAfter`.
  - Operações físicas (`DISPATCH_TO_COURIER`, `DELIVER_TO_DEST`, `PICKUP_FROM_DEST`, `RETURN_PICKUP_TO_ORIGIN`, `STASH_ORIGIN`, `CANCEL_WITH_STASH`) e ops desconhecidas:
    - `anyUnknown` (`snapshots` vazio, ou qualquer snapshot `!known()` ou `dimension != currentDimension`) → `KEEP_PENDING` (exceto `alreadyCommitted`).
    - `!anyUnknown`: `matchesAfter && !matchesBefore` → `COMMIT`; `matchesBefore && !matchesAfter` → `ROLLBACK`; ambos `true` → `COMMIT` somente se `inFlight` vazio e escrows iguais, senão `KEEP_PENDING`; ambos `false` → `RECOVER_IN_FLIGHT` se `inFlight` não vazio e callback disponível, senão `KEEP_PENDING`.
  - `RECOVER_IN_FLIGHT`: chama `inFlightRecovery` (credita `inFlight` no escrow durável) e só faz `COMMIT`/`ROLLBACK` se a re-observação física conhecida corresponder exclusivamente a `after` ou `before`; caso contrário permanece pendente sem lançar exceção para o tick.
- **Tick (`DeliveryManager.tick()`) com WA pendente**:
  - **Nunca suspende o `tick()` inteiro.** Retenta `data.reconcilePendingWriteAhead(observeAll(), this::recoverInFlight)` no máximo a cada `WA_RETRY_INTERVAL_TICKS = 100` ticks (primeira tentativa imediata: `lastWaRetryTick` inicializado em `-100`).
  - `observeAll()` inclui `observeFor(wa.after(), wa.afterLedger())` para `wa.manifestId()` mesmo quando o manifesto ainda não existe em `data.getManifests()` (ex.: WA de `CREATE_RESERVE` interrompido).
  - Quando `reconcilePendingWriteAhead` retorna `true`, restaura o ledger em memória (`ledger.restore(data.getLedgerRecords())`), limpa tracking do manifesto do WA e remove de `bootIssues` as entradas `"Write-ahead pendente..."` daquele UUID.
  - Enquanto `data.hasPendingWriteAhead()` continuar `true`: pula no loop apenas o manifesto `waId` e emite log de espera via `logWaitingThrottled` (no máximo 1 vez a cada 400 ticks). No `catch (RuntimeException e)` do loop de manifestos, se `data.hasPendingWriteAhead()` for true (outro manifesto tentou `transact` e esbarrou no WA único por dimensão), usa `logWaitingThrottled` em vez de `LOGGER.error`.
- **Reconciliação estrutural no boot (`reconcileOnBoot`)**:
  - Não compara estoque global de Warehouse contra custódia de manifesto (Warehouse é compartilhada e pode estar em chunk descarregado).
  - Checa custódia `WITH_COURIER` contra o **escrow durável** (`escrow.getOrDefault(id, List.of())` deve ser igual a `m.getCargo()` — invariante gravado atomicamente no commit).
  - Chama `CargoLedger.reconcileWithExpected(manifests, ledger, Map.of(), Map.of())` para invariantes estruturais (manifesto sem ledger, ledger órfão/duplicado, kind/carga divergente, `DONE` sem custódia entregue, `CANCELLED`/`FAILED` sem liberação).
  - `expectedPhysical` não retorna `null` por `originPos`/`destPos` nulos e mapeia `RELEASED` para `ORIGIN_WAREHOUSE` com `cargo`.
  - `pendingMutations` são reportadas em `INFO` (concluídas em `completePendingIfLoaded` no tick), não como `bootIssues`.
- **Manifesto sem ledger (`tickManifest` com `rec == null` → `recoverMissingLedger(m, now)`)**:
  - Com escrow durável: se Warehouse de origem carregada → `transact(OP_CANCEL_WITH_STASH, ...)` inserindo **exatamente `data.getEscrow(id)`** na origem e encerrando em `CANCELLED` (se `isBeforeFinalDelivery()`) ou `FAILED`/`ledger_recovered` (senão), custódia `RELEASED`, `courier(null, null)`. Se origem descarregada → `restoreCourierById(m)` + `logWaitingThrottled` sem tocar em itens.
  - Sem escrow durável: **nunca insere itens**; `transact(OP_CANCEL_RELEASE, m, RELEASED, terminal, RELEASED, List.of(), () -> restoreCourierById(m))` + `clearTracking`. Nunca repete `LOGGER.error` 20×/s.
