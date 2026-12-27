# LESSONS.md — Erros resolvidos e notas de build

## A1 — Build / Gradle
1. **ForgeGradle `[7.0.29,8.0)` com wrapper Gradle 8.8**: o range resolvia para versão mais nova que exige Gradle 9.3.0 (`ERROR: ForgeGradle 7 requires Gradle 9.3.0 or later to run`). Fixar `7.0.29` não ajudou: a versão `7.0.29` publicada também impõe esse requisito neste ambiente.
   - **Solução**: migrar para ForgeGradle `6.0.36` (buildscript `classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.36'`) + `fg.deobf(...)` nas dependências LDTTeam, removendo `net.minecraftforge.renamer`. Validado com `.\gradlew.bat dependencies --configuration compileClasspath` e `.\gradlew.bat clean build` (BUILD SUCCESSFUL, `reobfJar` executado).
2. **FG 6.0.36 `runs` DSL**: `configureEach { workingDir = ... }` falha com `groovy.lang.MissingPropertyException: workingDir` (`MinecraftExtension.propertyMissing`).
   - **Solução**: usar `workingDirectory project.file('run')` dentro de cada `client` / `server`.
3. **Wrapper gerado dentro do projeto com plugin FG7**: `gradle wrapper` falha durante a configuração do build antes de gerar os arquivos.
   - **Solução**: gerar o wrapper em diretório temporário com `settings.gradle` mínimo e copiar `gradlew`, `gradlew.bat` e `gradle/wrapper/*` para a raiz do projeto.
4. **PowerShell + `workdir` do harness**: comandos sem `workdir` explícito podem falhar porque o diretório padrão (`Projeto Padrão`) não existe no contexto do shell; sempre informar `workdir` do projeto.

## A3 — Custódia de carga / sobrevivência à morte do colono
1. `EntityCitizen.die()` derruba `InventoryCitizen` e chama `removeCivilian` **antes** de postar `CitizenDiedModEvent`. Tentar recuperar carga do inventário do colono no handler de morte sempre vê inventário vazio.
   - **Solução**: `WITH_COURIER` passou a usar escrow durável no `DeliverySavedData` por UUID do manifesto; `CourierInventory.java` foi removido. Nenhuma classe em `src/main` referencia `InventoryCitizen`.
2. Reinserção de `inFlight` no `catch` de `transact` somada ao rollback do write-ahead poderia duplicar itens.
   - **Solução**: remover a recuperação do `catch`; rollback restaura `beforeEscrow` e a mutação física já é auto-reversível (`WarehouseInventory.extract`/`insert`).
3. `commit`/`rollback` removiam o arquivo durável antes de persistir o `SavedData` principal, abrindo janela de perda se o processo caisse no meio.
   - **Solução**: aplicar estado + escrow, `flushMain()` e só então apagar o WA; boot reconcilia de forma idempotente.
4. `CargoEntry.merge` aceita apenas uma `List<CargoEntry>`; combinar escrow + `inFlight` exige concatenar em lista nova antes de chamar `merge`.
5. A4 após a migração: `.\gradlew.bat clean build` BUILD SUCCESSFUL (22 testes JUnit, 0 falhas/erros; único aviso: depreciação de `ModLoadingContext.get()` em `ColonyLogisticsConfig`).
