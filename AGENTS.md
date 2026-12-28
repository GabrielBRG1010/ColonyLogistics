# AGENTS.md — Colony Logistics (add-on MineColonies)

## Alvo fixo (NÃO alterar sem aprovação explícita do usuário)
- Minecraft: `1.20.1`
- Forge: `1.20.1-47.4.32` (`loaderVersion [47,)`)
- JDK: `17` (`JavaLanguageVersion.of(17)`)
- Gradle wrapper: `8.8`; ForgeGradle `6.0.36` (buildscript classpath) + `fg.deobf(...)` (sem `net.minecraftforge.renamer`)
- Mapeamento: `official 1.20.1`
- Pacote / modid: `com.pontozerus.colonylogistics` / `colonylogistics`
- Dependências obrigatórias (mesmas versões em `build.gradle` e `mods.toml`):
  - MineColonies `1.20.1-1.1.1318` (CurseForge `245506:9624306`)
  - Structurize `1.20.1-1.0.826` (CurseForge `298744:9680013`)
  - BlockUI `1.20.1-1.0.193` (CurseForge `522992:7541343`)
  - Domum Ornamentum `1.20.1-1.0.296` (CurseForge `527361:7585567`)
  - MultiPiston `1.20-1.2.43-RELEASE` (CurseForge `303278:5204918`)
  - TownTalk `1.20.1-1.1.0` (CurseForge `900364:5355511`, instância de teste)
- Decisões de config aprovadas:
  - `onCourierDeath = STASH_IN_ORIGIN_WAREHOUSE`
  - `unloadedBehavior = SIMULATED_ADVANCE`

## Comandos obrigatórios
- Compilar + testes: `.\gradlew clean build`
- Apenas testes puros: `.\gradlew test --info`
- Cliente de teste: `.\gradlew runClient`
- Servidor de teste: `.\gradlew runServer`
- Sempre ler o log completo (`build/reports/tests`, `logs/latest.log`) antes de pedir correção.

## Proibições
- PROIBIDO modificar, descompilar e reempacotar o `.jar` original do MineColonies/Structurize.
- PROIBIDO substituir o motor de pathfinding do MineColonies: usar `IMinecoloniesNavigator.setPathJob` + `PathJob*` nativos.
- PROIBIDO inventar assinaturas de API: se um método não foi verificado no fonte/maven da versão fixada, PARAR e pedir referência ao Agente Arquiteto / usuário.
- PROIBIDO mover itens fora do serviço transacional único (`CargoLedger`).
- PROIBIDO gravar `ItemStack` em SavedData sem gravar o manifesto antes (write-ahead) e reconciliar no boot.
- PROIBIDO texar chunks de forma permanente: tickets são temporários e sempre liberados.
- PROIBIDO misturar lógica de mundo (SavedData/entidade) em classes de domínio puro testáveis por JUnit.

## Contratos entre módulos
- `domain.*`: sem classes `net.minecraft` / `com.minecolonies` (testável sem carregar o jogo).
- `storage.*`: `SavedData` + serialização NBT + reconciliação (revisão obrigatória A3).
- `logistics.*`: máquina de estados, rota/waypoints, `TransportMode`, agendamento por tick.
- `integration.*`: adaptadores para API MineColonies (`IColonyManager`, `IWareHouse`, `IMinecoloniesNavigator`).
- `command.*` / `gui.*`: entrada do usuário; nunca acessam inventário diretamente, só via `CargoLedger`.

## Checklist antes de editar qualquer arquivo
1. Ler este `AGENTS.md`.
2. Confirmar a fase atual e o contrato aprovado em `API_CONTRACT.md`.
3. Rodar `.\gradlew build` ao final da fatia e registrar erros resolvidos em `LESSONS.md`.

## Git / GitHub — obrigatório após toda alteração (pedido explícito do usuário)
- Remote oficial: `https://github.com/GabrielBRG1010/ColonyLogistics` (`origin`, branch `main`).
- **Sempre que fizer qualquer alteração no mod** (código Java, recursos/XML/lang, `build.gradle`, `gradle.properties`, `.gitignore` ou docs do projeto como `API_CONTRACT.md`/`LESSONS.md`), logo após validar (`.\gradlew build` / `clean build`), atualizar `LESSONS.md` se houve erro resolvido e instalar o JAR de teste se aplicável, **portar imediatamente para o Git**: `git add` dos arquivos pertinentes, `git commit -m "<resumo claro da mudança>"` e `git push origin main`.
- Nunca commitar `.gradle/`, `build/`, `run/`, `logs/` nem `*.log` (garantido por `.gitignore`; conferir `git status` antes do commit). Não usar `git push --force` sem pedido explícito do usuário.
- Antes de dar a tarefa por concluída, confirmar que o `push` terminou com sucesso e que `git status` não tem alterações pendentes da tarefa.
- Ferramentas instaladas via winget: se `git` ou `gh` não estiverem no `PATH` da sessão PowerShell atual, usar `"C:\Program Files\Git\cmd\git.exe"` e `"C:\Program Files\GitHub CLI\gh.exe"` (ou acrescentá-los ao `$env:Path`).
