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
- `com.minecolonies.api.colony.managers.interfaces.ICitizenManager` → `getCitizens()`, `getJoblessCitizen()`
- `com.minecolonies.api.colony.ICitizenData` → `getJob()`, `getEntity()`, `getId()`
- `com.minecolonies.api.entity.citizen.AbstractEntityCitizen` → `getNavigation()`, `getCitizenData()`, `getInventoryCitizen()`, `getCitizenColonyHandler()`
- `com.minecolonies.api.entity.pathfinding.IMinecoloniesNavigator` → `setPathJob(AbstractPathJob, BlockPos, double, boolean)`, `getPathResult()`, `recalc()`
- `com.minecolonies.core.entity.pathfinding.pathjobs.PathJobMoveToLocation` → `new PathJobMoveToLocation(Level, BlockPos, BlockPos, int, Mob)`
- `com.minecolonies.api.items.ModTags` → `pathingBlocks` (`minecolonies:pathblocks`)
- `com.minecolonies.api.eventbus.events.colony.citizens.CitizenDiedModEvent` → `getCitizen()`, `getSource()`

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
4. **Injeção de `BuildingEntry.ModuleProducer` na Warehouse** permanece reservada para a Fase 2 (GUI).

## Correções obrigatórias da revisão A3 (aplicadas na fatia 2)
- Write-ahead gravado atomicamente em `data/colonylogistics_writeahead.dat` **antes** de qualquer mutação física; contém estado `before` + `after` + dimensão + posição (`originPos`, `destPos`).
- `reconcileOnBoot` decide commit vs. rollback por **localização física exata** (dimensão + contêiner + posição + carga), nunca por contagem plana; chunk descarregado é `UNKNOWN`, nunca "vazio".
- `PendingPhysicalMutation` persistida antes do `commit` para mutações de TE adiadas (`SIMULATED_ADVANCE`), liberada somente após confirmação no chunk carregado.
- `ManifestSerializer.toItemStacks` subdivide contagens pelo `maxStackSize` do item; NBT canonicalizado antes do Base64; `itemId`/NBT validados no load.
- Manifesto validado contra a dimensão do `ServerLevel` no load; UUIDs duplicados vão para quarentena; `commit` valida conservação de carga entre `before`/`after`.

## Correção A3 (fatia 3b) — custódia `WITH_COURIER` em escrow durável
- **Achado de bytecode em `EntityCitizen.die()`** (jar deobfuscado `minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar`): `InventoryUtils.dropItemHandler(citizenData.getInventory(), ...)` (~offset 300) e `removeCivilian` (~535) executam **antes** de `EventBus.post(new CitizenDiedModEvent(...))` (~632). Portanto nenhum item de manifesto pode residir em `InventoryCitizen`.
- **Invariante**: `WITH_COURIER` ⇒ carga integral em `DeliverySavedData.escrow[manifestId]` (NBT em `TAG_ESCROW`, atrelado ao UUID do manifesto, sem dependência de chunk/entidade). Qualquer outra custódia ⇒ escrow vazio. O colono continua fazendo o trajeto manualmente, sem carregar `ItemStack`.
- `WriteAheadSpec` grava `beforeEscrow`/`afterEscrow` no `data/colonylogistics_writeahead.dat`; `commit` aplica `afterEscrow` e `rollback` aplica `beforeEscrow`. Ambos persistem o `SavedData` principal **antes** de remover o arquivo durável (reconciliação idempotente se o processo cair nessa janela).
- `releaseEscrowTo` insere fisicamente na Warehouse **antes** de o commit limpar o escrow: nunca há janela sem carga nem duplicação.
- `observeFor` observa sempre origem, destino e `COURIER` (escrow durável, sempre `known`); `reconcileOnBoot` usa `withEscrow(snapshots, dim, writeAhead.beforeEscrow()/afterEscrow+inFlight)` para decidir commit/rollback sem ambiguidade mesmo quando a carga está no escrow e na Warehouse ao mesmo tempo.
- `transact` não reinsere carga no `catch`: a mutação física reverte a si própria e o rollback restaura o escrow do WA, eliminando risco de duplicação.
