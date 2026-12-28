# Guia Abrangente — Como criar mods para MineColonies (1.20.1 / 1.1.1318)

> **Companheiro de** `GUIA_REUTILIZAVEL.md` (build Forge, recursos/BlockUI, persistência, forense, checklist).
> **Versão verificada**: Minecraft `1.20.1`, Forge `47.4.32`, MineColonies `1.20.1-1.1.1318`, Structurize `1.20.1-1.0.826`, BlockUI `1.20.1-1.0.193`, mapeamentos `official 1.20.1`.
> **Fonte de verdade de toda assinatura abaixo**: `javap` / `javap -c -p` sobre
> `C:\Users\Gabriel\.gradle\caches\forge_gradle\deobf_dependencies\com\ldtteam\minecolonies\1.20.1-1.1.1318_mapped_official_1.20.1\minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar` (2560 classes).
> Nenhuma assinatura foi inventada; onde um comportamento só foi provado por bytecode ou por log real de execução, isso está explicitado. **Se uma classe/método que você precisa não estiver neste documento nem no seu `javap`, PARE e obtenha a referência da versão fixada antes de escrever código.**

---

## Índice

- [1. Como a API é organizada (e como verificá-la)](#1-como-a-api-é-organizada-e-como-verificá-la)
- [2. Mapa mental da arquitetura do MineColonies](#2-mapa-mental-da-arquitetura-do-minecolonies)
- [3. Pontos de extensão oficiais](#3-pontos-de-extensão-oficiais)
- [4. Módulos de prédio e abas nativas (o ponto de extensão mais usado)](#4-módulos-de-prédio-e-abas-nativas-o-ponto-de-extensão-mais-usado)
- [5. Eventos: o EventBus próprio do MineColonies](#5-eventos-o-eventbus-próprio-do-minecolonies)
- [6. Cidadãos, jobs e IA](#6-cidadãos-jobs-e-ia)
- [7. Armazenamento, racks e RequestSystem](#7-armazenamento-racks-e-requestsystem)
- [8. Pathfinding nativo (regra obrigatória)](#8-pathfinding-nativo-regra-obrigatória)
- [9. Chunks, dimensões e persistência](#9-chunks-dimensões-e-persistência)
- [10. GUI, rede e separação cliente/servidor](#10-gui-rede-e-separação-clienteservidor)
- [11. Tabela de assinaturas verificadas](#11-tabela-de-assinaturas-verificadas)
- [12. Armadilhas reais (sintoma → causa → correção)](#12-armadilhas-reais-sintoma--causa--correção)
- [13. Checklist de um add-on MineColonies](#13-checklist-de-um-add-on-minecolonies)

---

## 1. Como a API é organizada (e como verificá-la)

O JAR de MineColonies traz três camadas distintas:

| Camada | Pacote | Papel |
|---|---|---|
| API pública | `com.minecolonies.api.*` | Interfaces, registries, eventos, utilitários — **é aqui que um add-on deve se apoiar** |
| Implementação da API | `com.minecolonies.apiimp.*` | Liga a API às implementações internas |
| Core | `com.minecolonies.core.*` | Implementações concretas (`BuildingModules`, `AbstractEntityAIBasic`, `PathJobMoveToLocation`, `AbstractModuleWindow`, …). Alguns pontos de extensão **só existem aqui** (ex.: `AbstractEntityAIBasic`, `PathJob*`, `AbstractModuleWindow`); usá-los é legítimo, mas exige verificação ainda mais rigorosa porque não há garantia de estabilidade entre versões |

Pacotes `com.minecolonies.api` existentes (verificados): `advancements`, `blocks`, `client`, `colony`, `compatibility`, `configuration`, `crafting`, `creativetab`, `enchants`, `entity`, `equipment`, `eventbus`, `inventory`, `items`, `loot`, `network`, `quests`, `research`, `sounds`, `tileentities`, `util`, mais `IMinecoloniesAPI` e `MinecoloniesAPIProxy` na raiz.

### 1.1 Procedimento obrigatório de verificação

```powershell
$jar   = "C:\Users\Gabriel\.gradle\caches\forge_gradle\deobf_dependencies\com\ldtteam\minecolonies\1.20.1-1.1.1318_mapped_official_1.20.1\minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar"
$javap = "C:\Program Files\Java\jdk-17\bin\javap.exe"

# 1) Listar classes
& "C:\Program Files\Java\jdk-17\bin\jar.exe" tf $jar | Where-Object { $_ -match '\.class$' }

# 2) Assinaturas públicas/privadas de uma classe
& $javap -cp $jar -p com.minecolonies.api.colony.IColonyManager

# 3) Comportamento real (ex.: ordem de chamadas, discard(), limites)
& $javap -cp $jar -c -p com.minecolonies.core.entity.pathfinding.navigation.MinecoloniesAdvancedPathNavigate
```

**Regras:**
1. Procurar o JAR deobf em `.gradle\caches\forge_gradle\deobf_dependencies\` — **não** varrer todo `.gradle\caches` recursivamente.
2. Conferir sempre a versão no nome do arquivo; `mods.toml` e `build.gradle` devem declarar exatamente a mesma versão verificada.
3. Verificar **o dot-binding e o supertipo**: `getCitizen()` herdado de `IColony`, `getId()` herdado de `ICivilianData`, etc., aparecem ao inspecionar a hierarquia, não a interface folha.
4. Registar cada assinatura usada em `API_CONTRACT.md` do projeto. Se algo não está no JAR verificado, **parar e pedir referência** — nunca «testar compilando».
5. **Proibido** descompilar/reempacotar o JAR original do MineColonies/Structurize para «corrigir» algo. Integrar só por API e bytecode verificado.

---

## 2. Mapa mental da arquitetura do MineColonies

```
Forge mod bus / registries
        │
        ▼
IMinecoloniesAPI.getInstance()  ──► getColonyManager(), getEventBus(),
        │                           getBuildingRegistry(), getJobRegistry(),
        │                           getBuildingDataManager(), getJobDataManager(), ...
        ▼
IColonyManager  (singleton de mundo: getColonies(Level), getColonyByWorld, getColonyViews, ...)
        │
        ├── IColony (server)  ◄──►  IColonyView (client)
        │      ├── getCitizenManager()  ──► ICitizenManager.getCitizens() ──► ICitizenData
        │      │                                                    ├── getJob() ──► IJob ──► IJob.getWorkerAI()
        │      │                                                    └── getEntity() ──► Optional<AbstractEntityCitizen>
        │      ├── getServerBuildingManager() ──► IRegisteredStructureManager.getWareHouses()
        │      ├── getRequestManager() ──► IRequestManager (tokens, createRequest, assignRequest, ...)
        │      ├── getWayPoints() / addWayPoint(BlockPos, BlockState)
        │      └── getDimension() / getWorld() / getID() / getName() / getPermissions()
        │
        └── IBuilding (server)  ◄──►  IBuildingView (client)
               ├── módulos: IBuildingModule / IBuildingModuleView (runtimeID compartilhado)
               ├── getHandlers()  ◄── NÃO são os racks da Warehouse!
               └── para Warehouse: IWareHouse.getTileEntity() ──► AbstractTileEntityWareHouse
                                                                     └── racks: AbstractTileEntityRack
```

**Servidor vs. cliente:** quase toda entidade tem par `X` / `XView`. `IColonyView extends IColony`, `IBuildingView` é uma interface separada (não estende `IBuilding`). Nunca chame métodos de `IBuilding` a partir de `IBuildingView`; e nunca toque em `IColonyView` em código de servidor. `IBuildingView.getColony()` retorna `IColonyView`, embora exista um `default IColony getColony()` herdado de `ICommonBuilding` — o compilador escolhe o mais específico na view.

---

## 3. Pontos de extensão oficiais

Todos os registros de MineColonies são `IForgeRegistry` expostos por `IMinecoloniesAPI`:

| Registro | Getter em `IMinecoloniesAPI` | Entry / Builder verificado |
|---|---|---|
| Prédios | `getBuildingRegistry()` | `BuildingEntry`, `BuildingEntry.Builder`, `BuildingEntry.ModuleProducer<M,V>` |
| Jobs | `getJobRegistry()` | `JobEntry`, `JobEntry.Builder` |
| Extensões de prédio | `getBuildingExtensionRegistry()` | `BuildingExtensionRegistries.BuildingExtensionEntry$Builder` |
| Tipos de equipamento | `getEquipmentTypeRegistry()` | `EquipmentTypeEntry$Builder` |
| Receitas | `getRecipeTypeRegistry()`, `getCraftingTypeRegistry()` | `RecipeTypeEntry$Builder` |
| Tipos de guarda | `getGuardTypeRegistry()` | `GuardType` |
| Pesquisas | `getResearchRequirementRegistry()`, `getResearchEffectRegistry()`, `getResearchCostRegistry()` | `ModResearchRequirements$ResearchRequirementEntry`, `ModResearchEffects$ResearchEffectEntry`, `ModResearchCosts$ResearchCostEntry` |
| Eventos de colônia | `getColonyEventRegistry()`, `getColonyEventDescriptionRegistry()` | `ColonyEventTypeRegistryEntry`, `ColonyEventDescriptionTypeRegistryEntry` |
| Quests | `getQuestRewardRegistry()`, `getQuestObjectiveRegistry()`, `getQuestTriggerRegistry()`, `getQuestDialogueAnswerRegistry()` | `QuestRegistries$*Entry` |
| Felicidade | `getHappinessTypeRegistry()`, `getHappinessFunctionRegistry()` | `HappinessRegistry$*` |
| Interação | `getInteractionResponseHandlerRegistry()` | `InteractionResponseHandlerEntry$Builder` |
| Modelos / IA de mobs / navegação | `getModelTypeRegistry()`, `getMobAIRegistry()`, `getPathNavigateRegistry()` | ver JAR |

Além dos registries, os pontos de extensão práticos são:

1. **Módulos de prédio + views + aba BlockUI** — adicionar funcionalidade a um prédio já existente (ex.: aba nova na Warehouse) sem substituir o prédio.
2. **Novo `BuildingEntry` + `JobEntry` + IA** — criar prédio/trabalhador próprio, com schematic do Structurize, `AbstractBuilding`, `AbstractJob`, `AbstractEntityAIBasic`.
3. **Eventos do `EventBus` do MineColonies** — reagir a nascimento/morte de cidadão, criação/remoção de prédio/colônia, entrada de jogador, reload de receitas.
4. **`IRequestManager` / `IRequester` / `IRequestResolverProvider`** — participar do sistema de pedidos (fazer pedidos, resolver pedidos, overrule com `ItemStack`).
5. **Pathfinding nativo via `IMinecoloniesNavigator.setPathJob`** — mover cidadãos sem reescrever o motor.

### 3.1 `BuildingEntry.Builder` e `JobEntry.Builder` (assinaturas verificadas)

```java
// BuildingEntry.Builder (classe final)
new BuildingEntry.Builder()
    .setBuildingBlock(AbstractColonyBlock<?>)
    .setBuildingProducer(BiFunction<IColony, BlockPos, IBuilding>)
    .setBuildingViewProducer(Supplier<BiFunction<IColonyView, BlockPos, IBuildingView>>)
    .setRegistryName(ResourceLocation)
    .addBuildingModuleProducer(BuildingEntry.ModuleProducer)
    .createBuildingEntry();

// BuildingEntry (instância)
getTranslationKey() / getBuildingBlock() / getRegistryName()
produceBuilding(BlockPos, IColony) / produceBuildingView(BlockPos, IColonyView)
getModuleProducers() : List<BuildingEntry.ModuleProducer>
static produceModuleWithoutBuilding(String) / produceViewWithoutBuilding(String, IColonyView)
static getALlModuleProducers() : Map<String, ModuleProducer>   // atenção ao 'L' duplo no nome real!
static getProducer(String) / getProducer(int)

// BuildingEntry.ModuleProducer<MODULECLASS, VIEWCLASS>
public final String key;
new ModuleProducer<>(String key,
                     Supplier<IBuildingModule>,
                     Supplier<Supplier<IBuildingModuleView>>)
getRuntimeID() / hasView() / hasServerModule()

// JobEntry.Builder (classe final)
new JobEntry.Builder()
    .setJobProducer(Function<ICitizenData, IJob<?>>)
    .setJobViewProducer(Supplier<BiFunction<IColonyView, ICitizenDataView, IJobView>>)
    .setRegistryName(ResourceLocation)
    .createJobEntry();

// IBuildingDataManager.getInstance()
createFrom(IColony, CompoundTag) / createFrom(IColony, AbstractTileEntityColonyBuilding)
createFrom(IColony, BlockPos, ResourceLocation)
createViewFrom(IColonyView, BlockPos, FriendlyByteBuf)

// IJobDataManager.getInstance()
createFrom(ICitizenData, CompoundTag)
createViewFrom(IColonyView, ICitizenDataView, FriendlyByteBuf)
```

`ModBuildings` e `ModJobs` expõem as constantes dos prédios/jobs nativos (`ModBuildings.wareHouse`, `ModBuildings.deliveryman`, `ModJobs.DELIVERY_ID`, etc.) e `BuildingModules` expõe os `ModuleProducer` nativos (`WAREHOUSE_OPTIONS`, `WAREHOUSE_COURIERS`, `WAREHOUSE_REQUEST_QUEUE`, `COURIER_WORK`, `MIN_STOCK`, `SETTINGS_*`, `*_WORK`, …).

---

## 4. Módulos de prédio e abas nativas (o ponto de extensão mais usado)

Esta é a forma mais limpa de acrescentar uma UI ou lógica a um prédio existente **sem tocar no JAR do MineColonies**.

### 4.1 Contrato verificado

```java
interface IBuildingModule extends IHasDirty {
    IBuilding getBuilding();
    IBuildingModule setBuilding(IBuilding);
    IBuildingModule setProducer(BuildingEntry.ModuleProducer);
    BuildingEntry.ModuleProducer getProducer();
    default void serializeToView(FriendlyByteBuf, boolean);
    default void serializeToView(FriendlyByteBuf);
}

interface IBuildingModuleView {
    void deserialize(FriendlyByteBuf);
    IBuildingModuleView setBuildingView(IBuildingView);
    IBuildingModuleView setColonyView(IColonyView);
    IColonyView getColony();
    IBuildingView getBuildingView();
    boolean isPageVisible();                 // default
    BOWindow getWindow();                    // abstract
    default String getIcon() / ResourceLocation getIconResourceLocation();
    Component getDesc();
    <M extends IBuildingModule, V extends IBuildingModuleView> IBuildingModuleView setProducer(...);
    <M extends IBuildingModule, V extends IBuildingModuleView> ModuleProducer<M,V> getProducer();
}

abstract class AbstractBuildingModule implements IBuildingModule { ... markDirty(), clearDirty(), checkDirty() ... }
abstract class AbstractBuildingModuleView implements IBuildingModuleView { ... }
abstract class AbstractModuleWindow<T extends IBuildingModuleView> extends AbstractBuildingWindow<IBuildingView> {
    protected final T moduleView;
    AbstractModuleWindow(T, ResourceLocation);
    AbstractModuleWindow(BOWindow, T, ResourceLocation);
    protected void setHeader(MutableComponent);
}
```

### 4.2 Ciclo de vida (confirmado por bytecode em `BuildingDataManager`, `BuildingEntry`, `AbstractBuilding`, `AbstractBuildingView`)

1. `BuildingEntry.ModuleProducer` atribui `runtimeID = ++runtimeIdGenerator` no **construtor** e registra-se em `BuildingEntry.ALL_MODULES` (`getALlModuleProducers()`).
2. **A ordem de alocação dos `runtimeID` precisa ser idêntica em cliente e servidor.** Se você injeta um módulo numa lista de `getModuleProducers()` já inicializada, **antes** de alocá-lo toque no `<clinit>` que popula os módulos nativos (ex.: ler `BuildingModules.WAREHOUSE_OPTIONS`) para que todos os IDs nativos sejam consumidos na mesma ordem nos dois lados.
3. `BuildingDataManager.createFrom(...)` (de NBT ou de novo prédio) chama `BuildingEntry.produceBuilding(pos, colony)`, que instancia o `IBuilding` e para cada producer faz `setProducer`, `setBuilding`, `registerModule`. `AbstractBuilding.registerModule` ignora/loga `runtimeID` duplicado.
4. No cliente, `BuildingEntry.produceBuildingView` registra views apenas dos producers com `hasView()`. `AbstractBuildingView.deserialize` reconstrói cada módulo por `runtimeID` via `ALL_MODULES`; se a view não existir, **aborta a leitura com erro**. Portanto: `hasView() == true` e `serializeToView`/`deserialize` **simétricos** são obrigatórios. Um módulo stateless pode não escrever bytes e não ler nada.
5. **Thread-safety**: injetar módulos em `FMLCommonSetupEvent` **dentro de `event.enqueueWork(...)`**, nunca direto na thread paralela de carregamento (`ALL_MODULES` é `HashMap` e a lista de producers não é thread-safe).
6. A abertura da aba ocorre porque `AbstractBuildingWindow.shouldRenderDefaultSidebar() == true`: `TabsWindowModule` percorre `getAllModuleViews()` filtrando `isPageVisible()` e abre `moduleView.getWindow().open()`.

> **Caso real**: `colonylogistics_warehouse` injetado em `ModBuildings.wareHouse.get().getModuleProducers()`, com `WarehouseLogisticsModule extends AbstractBuildingModule` (stateless) e `WarehouseLogisticsModuleView extends AbstractBuildingModuleView` (`isPageVisible() = true`, ícone `colonylogistics:textures/gui/modules/warehouse_logistics.png` 20×20, `getWindow()` → `WindowWarehouseLogistics`). Ver `API_CONTRACT.md` da seção «Patch pós-Fase 1».

### 4.3 Regras de recursos para a aba

- `src/main/resources/pack.mcmeta` **na raiz do JAR** (`pack_format: 15`); sem ele o pack do mod é ignorado e XML/PNG/lang ficam invisíveis (`Missing metadata in pack mod:<id>`).
- `ResourceLocation` do XML **precisa do prefixo `gui/`**: `ResourceLocation.tryBuild("<modid>", "gui/layouthuts/layout<name>.xml")`. O `Loader.prepare` do BlockUI indexa por `listResources("gui", rl -> rl.getPath().endsWith(".xml"))`; sem `gui/` a chave não bate e o GUI reporta `Gui at "..." was not found!`.
- Ver `GUIA_REUTILIZAVEL.md` §2 para tags/XML, `pt_br.json`/`pt_pt.json`/`en_us.json` UTF-8 sem BOM e texturas reutilizáveis.

---

## 5. Eventos: o EventBus próprio do MineColonies

`IMinecoloniesAPI.getInstance().getEventBus()` **não é** o `ForgeBus` nem o `IEventBus` do Forge:

```java
interface EventBus {
    <T extends IModEvent> void subscribe(Class<T>, EventBus.EventHandler<T>);
    void post(IModEvent);
}
interface EventBus.EventHandler<T extends IModEvent> { void apply(T); }
```

Lista completa de `*Event` verificada no JAR `1.1.1318`:

```
AbstractModEvent
ColonyManagerLoadedModEvent           ColonyManagerUnloadedModEvent
CustomRecipesReloadedEvent
colony.AbstractColonyModEvent
colony.ColonyCreatedModEvent          colony.ColonyDeletedModEvent
colony.ColonyFlagChangedModEvent      colony.ColonyNameChangedModEvent
colony.ColonyPlayerRankChangedModEvent  colony.ColonyTeamColorChangedModEvent
colony.ColonyViewUpdatedModEvent
colony.buildings.AbstractBuildingModEvent
colony.buildings.BuildingAddedModEvent
colony.buildings.BuildingConstructionModEvent
colony.buildings.BuildingRemovedModEvent
colony.citizens.AbstractCitizenModEvent
colony.citizens.CitizenAddedModEvent   colony.citizens.CitizenBuriedModEvent
colony.citizens.CitizenDiedModEvent    colony.citizens.CitizenJobChangedModEvent
colony.citizens.CitizenRemovedModEvent
colony.permissions.PlayerEnteringModEvent  colony.permissions.PlayerLeavingModEvent
```

Assinaturas verificadas de eventos usados com frequência:

```java
CitizenDiedModEvent(ICitizenData, DamageSource);  DamageSource getDamageSource();  // NÃO é getSource()!
BuildingAddedModEvent(IBuilding);
ColonyCreatedModEvent(IColony);
```

`AbstractCitizenModEvent` fornece `getCitizen()` (retorna `ICitizen`); `AbstractColonyModEvent` fornece `getColony()`; `AbstractBuildingModEvent` fornece `getBuilding()`.

**Armadilha de ordem (provada por `javap -c -p` em `EntityCitizen.die()`)**: `InventoryUtils.dropItemHandler(citizenData.getInventory(), ...)` (~offset 300) e `removeCivilian` (~535) executam **antes** de `EventBus.post(new CitizenDiedModEvent(...))` (~632). Ou seja, quando seu handler de morte roda, **o inventário do cidadão já foi derrubado**. Consequência prática: carga crítica de um add-on **nunca** pode ficar em `InventoryCitizen`; precisa de custódia durável própria (`SavedData` / escrow).

> Para dano antes da morte, use o evento do Forge `LivingDamageEvent` (filtre `AbstractEntityCitizen` em `ServerLevel`) e `DamageSourceKeys.STUCK_DAMAGE` quando precisar proteger estafetas de dano de travamento. `net.minecraft.world.Difficulty` (não `net.minecraft.world.level.Difficulty`).

---

## 6. Cidadãos, jobs e IA

### 6.1 Interfaces verificadas

```java
interface ICitizenData extends ICivilianData, IQuestGiver, IQuestParticipant {
    IBuilding getHomeBuilding();  void setHomeBuilding(IBuilding);
    IBuilding getWorkBuilding();
    IJob<?> getJob();  void setJob(IJob<?>);  <J extends IJob<?>> J getJob(Class<J>);
    BlockPos getLastPosition();  void setLastPosition(BlockPos);
    Optional<AbstractEntityCitizen> getEntity();
    ICitizenHappinessHandler / ICitizenMournHandler / ICitizenSkillHandler / ICitizenDiseaseHandler ...
    JobStatus getJobStatus();  void setJobStatus(JobStatus);
    VisibleCitizenStatus getStatus();  void setVisibleStatus(...);
    void onRequestCompleted(IToken<?>);
    // getId(), getColony() vêm de ICivilianData / ICitizen
}

interface ICitizenJobHandler {
    void setModelDependingOnJob(IJob<?>);
    void onJobChanged(IJob<?>);
    <J extends IJob<?>> J getColonyJob(Class<J>);
    IJob<?> getColonyJob();
    boolean shouldRunAvoidance();
    void setWorkAI(ITickingStateAI);
    ITickingStateAI getWorkAI();
}

interface IJob<AI extends ITickingStateAI> extends INBTSerializable<CompoundTag> {
    JobEntry getJobRegistryEntry();
    ResourceLocation getModel();
    IColony getColony();
    Set<IToken<?>> getAsyncRequests();
    void createAI();  AI generateAI();  AI getWorkerAI();  void resetAI();
    ICitizenData getCitizen();
    IBuilding getWorkBuilding();  IAssignsJob getWorkModule();  boolean assignTo(IAssignsJob);
    BlockPos getBuildingPos();
    boolean isIdling();  boolean canAIBeInterrupted();  boolean allowsAvoidance();
    void serializeToView(FriendlyByteBuf);
    void onRemoval();  void processOfflineTime(long);
}

class AbstractEntityAIBasic<J extends AbstractJob<?,J>, B extends AbstractBuilding> extends AbstractAISkeleton<J> {
    public final B building;
    protected BlockPos walkTo;  ...
    protected final boolean walkToBuilding(); / walkToWorkPos(BlockPos); / walkToSafePos(BlockPos);
    public boolean canGoIdle();   // bytecode: retorna false
    public abstract Class<B> getExpectedBuildingClass();
    public boolean checkIfRequestForItemExistOrCreate(ItemStack);
    public boolean checkIfRequestForItemExistOrCreate(IDeliverable);
    public boolean checkIfRequestForItemExistOrCreateAsync(ItemStack, int, int, boolean);
    ...
}
```

`ModJobs.DELIVERY_ID` é o `ResourceLocation` do Deliveryman. Para identificar um estafeta, verifique `citizen.getJob() != null && citizen.getJob().getJobRegistryEntry() != null && ModJobs.DELIVERY_ID.equals(entry.getKey())` — **nunca use `getJoblessCitizen()`**.

### 6.2 Identidade de cidadão é `(colonyId, citizenId)`

`CitizenManager.topCitizenId` é **por colônia**: cada colônia tem cidadãos `1, 2, 3...`. Um `citizenId` só identifica um cidadão dentro de `(colonyId, citizenId)`. Qualquer mapa de IA salva, suspensão, tracking ou recuperação precisa da chave composta; caso contrário colônias diferentes colidem.

### 6.3 Suspender/substituir a IA de um cidadão (sem quebrar casts nativos)

Se o seu add-on toma controle temporário de um cidadão:

- Estenda `AbstractEntityAIBasic<JobDeliveryman, AbstractBuilding>` (não `AbstractAISkeleton` direto), com `tick()` noop e `getExpectedBuildingClass() = AbstractBuilding.class`: há casts nativos sem guarda em `EntityCitizen.interact`, `CitizenAI` e `AbstractJob.getWorkerAI`.
- **Construa a nova IA antes de mexer em `ICitizenJobHandler.setWorkAI`** — o construtor de `AbstractEntityAIBasic` exige `workBuilding instanceof AbstractBuilding` e chama `setJob(null)` se não for.
- Salve a IA original (`handler.getWorkAI()`) em mapa `Map<String, SavedAi>` chaveado por `colonyId + ":" + citizenId`, apenas se não for nula, e **não sobrescreva** se a IA atual já for a sua (idempotência).
- Na restauração: mesma entidade → `setWorkAI(saved.ai())`; entidade recriada com building válido → `citizen.getJob().createAI()`; sem building válido → `setWorkAI(null)`; em seguida `job.resetAI()`. Em `catch`, garanta que a IA noop nunca fique presa.
- **Sempre verifique o retorno de `suspend(citizen)`**: `CourierSelection.requireDeliveryman` pode devolver um fallback sem entidade carregada e a suspensão retorna `false` silenciosamente.

### 6.4 `IColonyManager` e acesso a colônias

```java
IColonyManager.getInstance()
  getColonies(Level) / getAllColonies() / getColonyByWorld(int, Level)
  getColonyByDimension(int, ResourceKey<Level>) / getColonyByPosFromWorld(Level, BlockPos)
  getColonyViews(Level) / getColonyView(Level, BlockPos) / getColonyView(int, ResourceKey<Level>)
  getClosestColony(Level, BlockPos) / getClosestColonyView(Level, BlockPos)
  getBuilding(Level, BlockPos) / getBuildingView(ResourceKey<Level>, BlockPos)
  isCoordinateInAnyColony(Level, BlockPos) / getMinimumDistanceBetweenTownHalls()
  onWorldLoad(Level) / onWorldUnload(Level) / onWorldTick(LevelTickEvent)
```

`IColony` fornece `getID()`, `getName()`, `getDimension()`, `getWorld()`, `getCenter()`, `getCitizenManager()`, `getServerBuildingManager()` (`IRegisteredStructureManager`, com `getWareHouses()`), `getRequestManager()`, `getPermissions()`, `getWayPoints()` (`Map<BlockPos, BlockState>`), `addWayPoint(BlockPos, BlockState)`, `getTicketedChunks()`, `getLoadedChunks()`, `isActive()`, `markDirty()`.

---

## 7. Armazenamento, racks e RequestSystem

### 7.1 Onde os itens realmente ficam

```java
interface IWareHouse extends IBuilding {
    boolean canAccessWareHouse(ICitizenData);
    void upgradeContainers(Level);
    AbstractTileEntityWareHouse getTileEntity();
    boolean hasContainerPosition(BlockPos);
}

abstract class AbstractTileEntityWareHouse extends TileEntityColonyBuilding {
    boolean hasMatchingItemStackInWarehouse(Predicate<ItemStack>, int);
    boolean hasMatchingItemStackInWarehouse(ItemStack, int, boolean);
    boolean hasMatchingItemStackInWarehouse(ItemStack, int, boolean, boolean, int);
    List<Tuple<ItemStack, BlockPos>> getMatchingItemStacksInWarehouse(Predicate<ItemStack>);
    void dumpInventoryIntoWareHouse(InventoryCitizen);
}

abstract class AbstractTileEntityRack extends BlockEntity implements MenuProvider {
    protected boolean inWarehouse;  protected BlockPos buildingPos;
    protected ItemStackHandler inventory;
    IItemHandlerModifiable getInventory();
    int getFreeSlots(); / int getCount(ItemStack, boolean, boolean);
    boolean hasItemStack(ItemStack, int, boolean); / boolean hasSimilarStack(ItemStack);
    void updateItemStorage(); / void upgradeRackSize();
}
```

**Diferença crítica:** `IBuilding.getHandlers()` (`List<IItemHandler>`) devolve os inventários de trabalhadores + capability do TE do prédio, **não os racks**. Os itens de uma Warehouse ficam em `TileEntityRack`; para consultar use `AbstractTileEntityWareHouse.getMatchingItemStacksInWarehouse(...)` (devolve `Tuple<ItemStack, BlockPos>` com a posição do rack) e para inserir/extrair use `TileEntityWareHouse.getRackForStack(ItemStack)` → `AbstractTileEntityRack.getInventory()`.

### 7.2 Uma colônia pode ter várias Warehouses

`colony.getServerBuildingManager().getWareHouses()` é uma **lista**. Em um save real (`colony1.dat` / `Whitestone`) havia 3 Warehouses: `(-7377,85,-1406)` com 12 racks, `(-7358,71,-1388)` com 184 racks e `(-7609,63,-1428)` com 184 racks. **Nunca assuma `getWareHouses().get(0)`**: o jogador pode estar em cima da primeira (pequena) enquanto o item está na segunda, e `get(0)` faz o mod rejeitar `SEND`/`PICKUP` com «não possui a carga completa». Use a `warehousePos` aberta pelo jogador ou itere todas as Warehouses da colônia na dimensão correta.

### 7.3 RequestSystem

```java
interface IRequestManager extends INBTSerializable<CompoundTag>, ITickable {
    IColony getColony();  IFactoryController getFactoryController();
    <T extends IRequestable> IToken<?> createRequest(IRequester, T);
    void assignRequest(IToken<?>);
    default <T extends IRequestable> IToken<?> createAndAssignRequest(IRequester, T);
    IToken<?> reassignRequest(IToken<?>, Collection<IToken<?>>);
    IRequest<?> getRequestForToken(IToken<?>);
    IRequestResolver<?> getResolverForToken(IToken<?>);
    void updateRequestState(IToken<?>, RequestState);
    void overruleRequest(IToken<?>, ItemStack);
    void onProviderAddedToColony(IRequestResolverProvider);
    void onProviderRemovedFromColony(IRequestResolverProvider);
    void markDirty(); ...
}

interface IRequest<R extends IRequestable> {
    <T extends IToken<?>> T getId();  TypeToken<? extends R> getType();
    RequestState getState();  void setState(IRequestManager, RequestState);
    IRequester getRequester();  R getRequest();  R getResult();  void setResult(R);  boolean hasResult();
    <T extends IToken<?>> T getParent();  boolean hasChildren();  ImmutableCollection<IToken<?>> getChildren();
    boolean canBeDelivered();  ImmutableList<ItemStack> getDeliveries();  void addDelivery(ItemStack);
    Component getShortDisplayString() / getLongDisplayString();
    List<ItemStack> getDisplayStacks();  ResourceLocation getDisplayIcon();
}
```

`IBuilding` implementa `IRequester` e `IRequestResolverProvider`, e oferece `createRequest(...)`, `getOpenRequests(int)`, `getCompletedRequestsOfCitizenOrBuilding(...)`, `markRequestAsAccepted(...)`, `overruleNextOpenRequestWithStack(ItemStack)`, `createPickupRequest(int, boolean)`, `reservedStacksExcluding(...)`.

**Quando fazer seu próprio transporte:** se o add-on move carga entre colônias com semântica transacional própria, **não misture com o `RequestSystem` nem com `InventoryCitizen`**; mantenha um ledger + escrow durável e um único serviço transacional. O `RequestSystem` é ótimo para pedidos internos de produção/construção, não para garantia de conservação de carga interestafeta.

---

## 8. Pathfinding nativo (regra obrigatória)

**Proibido substituir o motor de pathfinding do MineColonies.** Use `IMinecoloniesNavigator.setPathJob` + `PathJob*` nativos:

```java
interface IMinecoloniesNavigator {
    <T extends AbstractPathJob> PathResult<T> setPathJob(AbstractPathJob, BlockPos, double, boolean);
    void recalc();
    PathResult getPathResult();
    BlockPos getSafeDestination();
    Mob getOurEntity();
    void setPauseTicks(int);
    IStuckHandler<MinecoloniesAdvancedPathNavigate> getStuckHandler();
    void updateNodeReferences();
}

class PathJobMoveToLocation extends AbstractPathJob implements IDestinationPathJob {
    PathJobMoveToLocation(Level, BlockPos start, BlockPos destination, int, Mob);
    BlockPos getDestination();
    static boolean isJobFor(AbstractPathJob, BlockPos);
}

class PathingOptions {
    PathingOptions();
    boolean canOpenDoors();       void setCanOpenDoors(boolean);
    boolean canUseRails();        void setCanUseRails(boolean);
    boolean canSwim();            void setCanSwim(boolean);
    boolean canEnterDoors();      void setEnterDoors(boolean);
    boolean canEnterGates();      void setEnterGates(boolean);
    PathingOptions withOnPathCost(double); / withSwimCost(double); / withJumpCost(double); ...
}
```

`AbstractEntityCitizen.getNavigation()` já retorna `AbstractAdvancedPathNavigate`; a implementação `MinecoloniesAdvancedPathNavigate` implementa `IMinecoloniesNavigator`. `AbstractAdvancedPathNavigate` tem `stop()`, `isDone()`, `getPathingOptions()`.

### 8.1 Salvaguardas descobertas por `javap -c -p` (não pule!)

1. **`discard()` do cidadão**: `MinecoloniesAdvancedPathNavigate.setPathJob` chama `ourEntity.discard()` se o chunk do `dest` novo **e** o chunk do `oldJob.getDestination()` estiverem descarregados. **Nunca** despache para alvo em chunk descarregado; use `WorldUtil.isBlockLoaded(level, pos)` antes de chamar `setPathJob`, e se nenhum ponto do segmento estiver carregado, não despache.
2. **Teleporte para casa + pausa de 6000 ticks**: se `start.distSqr(destination) > 810000` (> 900 blocos), o nativo teleporta o cidadão para casa e pausa a IA. Fatie pernas em **`≤ 700` blocos** (`distSqr ≤ 700²`).
3. **Preserve `PathingOptions`**: `options.importFrom(nav.getPathingOptions())` se não nulo; aplique bônus de `minecolonies:pathblocks` (`ModTags.pathingBlocks`) com `withOnPathCost(...)`, e `job.setPathingOptions(options)` antes de `setPathJob(job, destination, 1.0D, true)`.
4. **Dedup**: não re-despache se já existe `PathResult` ativo (`IN_PROGRESS_COMPUTING`, `CALCULATION_COMPLETE`, `IN_PROGRESS_FOLLOWING`/`COMPLETE` com `!nav.isDone()`) cujo job é `PathJobMoveToLocation` para o destino (`isJobFor`) ou cujo destino já está à frente no segmento.
5. **Stuck real**: só conte «não andou» quando a entidade está presente **e** em chunk entity-ticking (`WorldUtil.isEntityBlockLoaded`) **e** o alvo está em chunk carregado. Para `stop()` (zera `pathResult` e marca `CANCELLED`) antes de re-despachar.
6. **Chunk descarregado ≠Destino vazio**: com política `SIMULATED_ADVANCE`, avance por tempo/distância a partir de posição real (`current → lastKnownPos → deathPos → originPos`), **nunca** por cima de um cidadão que está caminhando num chunk ticking, e adie mutação de `BlockEntity` até o chunk carregar.

Utilitários úteis verificados: `WorldUtil.isBlockLoaded(LevelAccessor, BlockPos)`, `isEntityBlockLoaded(...)`, `isChunkLoaded(...)`, `markChunkDirty(Level, BlockPos)`, `getEntitiesWithinBuilding(...)`, `isDayTime(Level)`. `ModTags.pathingBlocks` (`minecolonies:pathblocks`), `dangerousBlocks`, `freeClimbBlocks`, `concreteBlocks`, `raw_ore`, etc.

---

## 9. Chunks, dimensões e persistência

### 9.1 Estrutura real de saves

- Colônias: `<mundo>/minecolonies/minecraft/<dim>/colony<N>.dat` (ex.: `overworld/colony1.dat`), com seções `Warehouses` (posições) e `Containers` (racks).
- `SavedData` do seu mod por dimensão: `level.getDataStorage()` → `getChunkSource().getDataStorage()` → **`DimensionDataStorage` próprio por dimensão** em `DimensionType.getStorageFolder(dimension, levelDir)/data`: Overworld `<mundo>/data/`, Nether `<mundo>/DIM-1/data/`, End `<mundo>/DIM1/data/`.
- **Erro real**: usar `server.getWorldPath(LevelResource.ROOT).resolve("data")` para o write-ahead fazia Nether/End sobrescreverem o WA do Overworld. Caminho correto: `DimensionType.getStorageFolder(level.dimension(), server.getWorldPath(LevelResource.ROOT)).normalize().resolve("data")`.
- NBT de `.dat` do Forge: o `CompoundTag` raiz costuma envolver os dados em `root.get("data", root)` — não assuma que as chaves estão na raiz.
- **Nunca edite `.dat` à mão**: curas de saves existentes devem ser código de reconciliação idempotente no boot/tick, com conservação de itens.

### 9.2 Write-ahead e custódia (regra de ouro para qualquer add-on que move itens)

1. **Um único serviço transacional** move itens; GUI/comando/rede só chamam esse serviço.
2. **Write-ahead durável antes de qualquer mutação física**, por dimensão, contendo `before` e `after` (manifesto, ledger, escrow, posição).
3. Ordem de commit/rollback: atualizar mapas → `writeAhead = null` **antes** de `flushMain()` → apagar arquivo WA por último.
4. `catch` da transação **nunca reinsere itens**: a mutação física é auto-reversível e o rollback restaura o escrow; reinserir duplica carga.
5. **Custódia `WITH_COURIER` ⇒ carga integral em escrow durável no `SavedData`**; qualquer outra custódia ⇒ escrow vazio. Nunca deixe carga em `InventoryCitizen` (prova: `EntityCitizen.die()` derruba o inventário antes do evento de morte).
6. Reconciliação no boot decide commit/rollback por **localização física exata** (dimensão + contêiner + posição + carga), nunca por contagem plana; `UNKNOWN` (chunk descarregado) não é «vazio».
7. **Tickets de chunk são temporários e sempre libertados**; nunca texar chunks permanentemente.

### 9.3 Dimensão

Valide sempre `colony.getDimension().location().equals(level.dimension().location())` antes de tocar em TE/colônias, e mantenha um `Manager`/`SavedData` **por dimensão** (iterando `server.getAllLevels()`). `IColonyManager.getColonyByWorld(int, Level)` usa a capability daquele `Level`, então uma colônia de outra dimensão não aparece.

---

## 10. GUI, rede e separação cliente/servidor

- **GUI**: `BOWindow` do BlockUI; para aba nativa, `AbstractModuleWindow<T extends IBuildingModuleView>` (ver §4). `ResourceLocation` com prefixo `gui/`, `pack.mcmeta` na raiz, chaves de lang UTF-8 sem BOM.
- **Rede**: `SimpleChannel` registrado no `FMLCommonSetupEvent`, mensagens `IMessage` com `encode`/`decode`/`handle(Supplier<NetworkEvent.Context>)`.
  - `PLAY_TO_SERVER`:-valide **no servidor** tudo: jogador dentro da distância da Warehouse aberta, posição bate com alguma `IWareHouse` da colônia, colônia na mesma dimensão, item existente em `BuiltInRegistries.ITEM` (não `AIR`), `1 <= count <= limite`, parceiro existe. Nunca confie em `colonyId`/`warehousePos`/`count` enviados pelo cliente.
  - `PLAY_TO_CLIENT`: handle executado em `context.enqueueWork(...)` + `DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> ClientAction::run)` com a classe client-only **isolada em classe aninhada** para não ser carregada em servidor dedicado.
  - `REFRESH`/snapshot não deve limpar `status`/mensagem de erro da aba: se limpar, o jogador nunca vê o motivo da rejeição.
- **Diagnóstico**: `logs/latest.log`, NBT e bytecode antes de supor. Ferramentas prontas em `GUIA_REUTILIZAVEL.md` §10: `png_ascii.py` (PNG→ASCII para ler GUI sem OCR) e `nbt_dump.py` (NBT `.dat`/`.mca` somente-leitura).

---

## 11. Tabela de assinaturas verificadas

Referência rápida (todas do JAR `minecolonies-1.20.1-1.1.1318_mapped_official_1.20.1.jar`):

| Classe | Métodos/campos verificados |
|---|---|
| `com.minecolonies.api.IMinecoloniesAPI` | `getInstance()`, `getColonyManager()`, `getEventBus()`, `getBuildingRegistry()`, `getJobRegistry()`, `getBuildingDataManager()`, `getJobDataManager()`, `getConfig()`, `getGlobalResearchTree()`, `onRegistryNewRegistry(NewRegistryEvent)` |
| `com.minecolonies.api.MinecoloniesAPIProxy` | `getInstance()`, `setApiInstance(IMinecoloniesAPI)` + implementa todos os getters acima |
| `com.minecolonies.api.colony.IColonyManager` | `getInstance()`, `getColonies(Level)`, `getAllColonies()`, `getColonyByWorld(int, Level)`, `getColonyByDimension(int, ResourceKey<Level>)`, `getColonyByPosFromWorld(Level, BlockPos)`, `getColonyViews(Level)`, `getColonyView(int, ResourceKey<Level>)`, `getClosestColony(Level, BlockPos)`, `getBuilding(Level, BlockPos)`, `isCoordinateInAnyColony(Level, BlockPos)`, `onWorldLoad/onWorldUnload/onWorldTick` |
| `com.minecolonies.api.colony.IColony` | `getID()`, `getName()`, `getCenter()`, `getDimension()`, `getWorld()`, `getCitizenManager()`, `getServerBuildingManager()`, `getRequestManager()`, `getPermissions()`, `getWayPoints()`, `addWayPoint(BlockPos, BlockState)`, `getTicketedChunks()`, `getLoadedChunks()`, `isActive()`, `markDirty()` |
| `com.minecolonies.api.colony.IColonyView` | `extends IColony`; `getCitizens()`, `getCitizenCount()`, `getPlayers()`, `getWorkOrders()`, `getFreePositions()`, `getFreeBlocks()`, `handleColonyViewMessage(...)` |
| `com.minecolonies.api.colony.buildings.IBuilding` | `getHandlers()`, `createRequest(...)`, `getOpenRequests(int)`, `markRequestAsAccepted(ICitizenData, IToken<?>)`, `overruleNextOpenRequestWithStack(ItemStack)`, `createPickupRequest(int, boolean)`, `getAllAssignedCitizen()`, `getSetting(...)`, `onColonyTick(IColony)`, `serializeToView(FriendlyByteBuf, boolean)`, `markDirty()` |
| `com.minecolonies.api.colony.buildings.views.IBuildingView` | `getID()`, `getParent()`, `getWindow()`, `openGui(boolean)`, `deserialize(FriendlyByteBuf)`, `getAllAssignedCitizens()`, `getOpenRequestsOfBuilding()`, `getColony()` → `IColonyView` |
| `com.minecolonies.api.colony.buildings.registry.BuildingEntry` | `produceBuilding(BlockPos, IColony)`, `produceBuildingView(BlockPos, IColonyView)`, `getModuleProducers()`, `produceModuleWithoutBuilding(String)`, `produceViewWithoutBuilding(String, IColonyView)`, `getALlModuleProducers()`, `getProducer(String)`, `getProducer(int)` |
| `BuildingEntry.Builder` / `ModuleProducer` | `setBuildingBlock`, `setBuildingProducer`, `setBuildingViewProducer`, `setRegistryName`, `addBuildingModuleProducer`, `createBuildingEntry` / `key`, ctor `(String, Supplier<IBuildingModule>, Supplier<Supplier<IBuildingModuleView>>)`, `getRuntimeID()`, `hasView()`, `hasServerModule()` |
| `IBuildingModule` / `IBuildingModuleView` | `getBuilding()`, `setBuilding`, `setProducer`, `getProducer`, `serializeToView(FriendlyByteBuf[, boolean])` / `deserialize`, `setBuildingView`, `setColonyView`, `isPageVisible()`, `getWindow()`, `getIconResourceLocation()`, `getDesc()` |
| `com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse` | `canAccessWareHouse(ICitizenData)`, `upgradeContainers(Level)`, `getTileEntity()` → `AbstractTileEntityWareHouse`, `hasContainerPosition(BlockPos)` |
| `AbstractTileEntityWareHouse` | `hasMatchingItemStackInWarehouse(...)`, `getMatchingItemStacksInWarehouse(Predicate<ItemStack>)` → `List<Tuple<ItemStack, BlockPos>>`, `dumpInventoryIntoWareHouse(InventoryCitizen)` |
| `AbstractTileEntityRack` | `getInventory()` → `IItemHandlerModifiable`, `getFreeSlots()`, `getCount(...)`, `hasItemStack(...)`, `hasSimilarStack(ItemStack)`, `updateItemStorage()` |
| `ICitizenData` | `getJob()`, `setJob`, `getWorkBuilding()`, `getHomeBuilding()`, `getEntity()` → `Optional<AbstractEntityCitizen>`, `getJobStatus()`, `isAsleep()` |
| `ICitizenJobHandler` | `getColonyJob()`, `getColonyJob(Class<J>)`, `setWorkAI(ITickingStateAI)`, `getWorkAI()`, `setModelDependingOnJob(IJob<?>)`, `shouldRunAvoidance()` |
| `IJob<AI>` / `JobEntry.Builder` | `getJobRegistryEntry()`, `getModel()`, `getColony()`, `generateAI()`, `getWorkerAI()`, `resetAI()`, `serializeToView(FriendlyByteBuf)` / `setJobProducer`, `setJobViewProducer`, `setRegistryName`, `createJobEntry()` |
| `AbstractEntityAIBasic<J,B>` | `public final B building`, `walkToBuilding()`, `walkToWorkPos(BlockPos)`, `walkToSafePos(BlockPos)`, `getExpectedBuildingClass()`, `canGoIdle()` (false), `checkIfRequestForItemExistOrCreate(...)` |
| `IRequestManager` / `IRequest` | `createRequest`, `assignRequest`, `createAndAssignRequest`, `getRequestForToken`, `updateRequestState`, `overruleRequest`, `onProviderAddedToColony`, `markDirty` / `getId`, `getState`, `getRequester`, `getDeliveries`, `getShortDisplayString`, `getDisplayStacks` |
| `IMinecoloniesNavigator` | `setPathJob(AbstractPathJob, BlockPos, double, boolean)`, `getPathResult()`, `recalc()`, `getSafeDestination()`, `getOurEntity()`, `setPauseTicks(int)`, `getStuckHandler()` |
| `PathJobMoveToLocation` / `PathingOptions` | `(Level, BlockPos, BlockPos, int, Mob)`, `getDestination()`, `static isJobFor(AbstractPathJob, BlockPos)` / `withOnPathCost(double)`, `setCanOpenDoors`, `setCanSwim`, `setEnterDoors`, `setEnterGates` |
| `WorldUtil` | `isBlockLoaded`, `isEntityBlockLoaded`, `isChunkLoaded`, `markChunkDirty`, `isDayTime`, `getEntitiesWithinBuilding` |
| `EventBus` / `EventBus.EventHandler` | `<T extends IModEvent> subscribe(Class<T>, EventHandler<T>)`, `post(IModEvent)` / `void apply(T)` |
| `CitizenDiedModEvent` | `(ICitizenData, DamageSource)`, `getDamageSource()` |

---

## 12. Armadilhas reais (sintoma → causa → correção)

| Sintoma observado | Causa verificada | Correção |
|---|---|---|
| `Gui at "..." was not found!`, ícone `FileNotFoundException` | Falta `pack.mcmeta` na raiz do JAR ou `ResourceLocation` sem prefixo `gui/` | `pack_format: 15` na raiz + `"gui/layouthuts/layout....xml"` |
| `AbstractBuildingView.deserialize` aborta ao abrir mundo | `ModuleProducer` injetado sem `hasView()` ou com `serializeToView`/`deserialize` assimétricos, ou `runtimeID` divergente client/server | Criar view, manter simetria, tocar `<clinit>` dos módulos nativos antes de alocar o ID, registrar em `enqueueWork` |
| Estafeta desaparece ao despachar perna longa | `setPathJob` chama `ourEntity.discard()` com destino + job antigo em chunks descarregados | Só despachar para `WorldUtil.isBlockLoaded`; não despachar se nada do segmento estiver carregado |
| Estafeta teleporta para casa e IA pausa 6000 ticks | `start.distSqr(destination) > 810000` no `setPathJob` nativo | Fatiar pernas em `≤ 700` blocos |
| Carga some ao morrer o estafeta | `EntityCitizen.die()` derruba `InventoryCitizen` **antes** de `CitizenDiedModEvent` | Carga em escrow durável no `SavedData` (`WITH_COURIER`) |
| Dois estafetas de colônias diferentes colidem | `citizenId` é sequencial **por colônia** | Chave composta `(colonyId, citizenId)` em maps/tracking/IA |
| `SEND`/`PICKUP` rejeitados apesar de o item existir na colônia | `getWareHouses().get(0)` aponta para Warehouse pequena; item está em outra | Usar `warehousePos` aberta ou iterar todas as Warehouses |
| Nether/End trava ou corrompe write-ahead do Overworld | Caminho WA via `server.getWorldPath(ROOT)/data` partilhado entre dimensões | `DimensionType.getStorageFolder(level.dimension(), root)/data` |
| Transação duplica itens após exceção | `catch` reinsere carga além do rollback | Nunca reinserir no `catch`; rollback restaura o escrow do WA |
| Chunk descarregado tratado como «estoque vazio» | Comparar manifesto contra contagem plana de inventário | `UNKNOWN` para chunk descarregado; reconciliação por localização física exata |
| GUI não mostra por que a ação falhou | `REFRESH` sobrescreve/limpa `status` | Manter `status` no snapshot até nova ação |
| `NoSuchMethodError` / compilação com método «inventado» | Assinatura deduzida de versão diferente | `javap` no JAR exato + `API_CONTRACT.md`; parar se não verificar |

---

## 13. Checklist de um add-on MineColonies

**Antes de escrever código**
- [ ] Versões fixas de MC/Forge/MineColonies/Structurize/BlockUI confirmadas em `build.gradle` e `mods.toml`.
- [ ] JAR deobf mapeado localizado em `.gradle\caches\forge_gradle\deobf_dependencies\`; toda assinatura necessária verificada com `javap` e registada em `API_CONTRACT.md`.
- [ ] Decidido o ponto de extensão: módulo de prédio, novo `BuildingEntry`+`JobEntry`, evento, `RequestSystem` ou apenas integração de leitura.

**Durante a implementação**
- [ ] Nenhum `.jar` de terceiro modificado/reempacotado; nenhum motor de pathfinding substituído.
- [ ] `domain.*` puro Java (sem `net.minecraft`, `net.minecraftforge`, `com.minecolonies`).
- [ ] Um único serviço transacional move itens; write-ahead durável por dimensão antes da mutação; reconciliação idempotente no boot; `catch` nunca reinsere carga.
- [ ] `WITH_COURIER` ⇒ escrow durável; nunca `InventoryCitizen` para carga de missão.
- [ ] Identidade de cidadão `(colonyId, citizenId)`; suspensão de IA verifica retorno e restaura sempre.
- [ ] `setPathJob` precedido de `WorldUtil.isBlockLoaded`, pernas `≤ 700` blocos, `PathingOptions` preservadas, dedup de `PathResult`, stuck só em chunk entity-ticking.
- [ ] Módulos: `runtimeID` determinístico client/server, `serializeToView`/`deserialize` simétricos, registro em `FMLCommonSetupEvent#enqueueWork`.
- [ ] Recursos: `pack.mcmeta` na raiz, `gui/` no `ResourceLocation`, lang UTF-8 sem BOM.
- [ ] Rede: validação server-side de distância/colônia/item/quantidade; handlers client isolados via `DistExecutor`.
- [ ] Tickets de chunk temporários e sempre libertados.

**Antes de entregar**
- [ ] `.\gradlew clean build` (ou `.\gradlew.bat clean build --console=plain`) e testes JUnit verdes; ler relatório completo.
- [ ] Teste em `runClient`/`runServer` com `logs/latest.log` e inspeção NBT (`nbt_dump.py`) — nunca corrigir por suposição/OCR duvidoso.
- [ ] Bump de `mod_version` e de testes com versão hardcoded; remover JAR antigo antes de instalar o novo em `mods/`.
- [ ] `LESSONS.md` atualizado se houve erro resolvido; `git add`/`commit`/`push origin main` (sem `--force`); `git status` sem pendências e `.gradle/`, `build/`, `run/`, `logs/`, `*.log` fora do commit.
