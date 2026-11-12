# Проверка читаемости структуры — 12 ноября 2026

## Изменения

- Основной module trading-simulation переименован в trading-system; всего модулей три.
- orders содержит модель, OrderReport, OrderUpdate, lifecycle, journal и OrderValidation.
  Прежний FixMessage переименован в нормализованный domain report; wire codes остаются в adapter.
- FIX adapter и его tests — orderentry.fix; OUCH codec/adapter/tests — orderentry.ouch.
- Runnable FixLifecycleExample (прежний StrategySimulator) и MockExchange — examples.fix.
- Основной build.gradle.kts стал 47 строк; A/B и JMH вынесены в gradle/book-benchmarks.gradle.kts.
- README содержит точку входа, поток событий и маршрут чтения. Новые отчёты собираются
  в одном датированном каталоге; существующие raw/source/checksum archives сохранены.

Public OrderBook package и правила matching/risk/lifecycle/accounting не менялись.
Общие value-validation bodies перенесены без изменения условий и exceptions.

## Проверка

JDK Corretto 21.0.4, Gradle Wrapper 9.6.0, Windows. JAVA_HOME задан только в процессе.

```powershell
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-system:testBoxedBook :trading-system:testPrimitiveBook :trading-system:jmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses :trading-system:simulationDemo :trading-system:fixLifecycleDemo --console=plain
```

| Suite | Tests | Failures / errors / skipped |
|---|---:|---|
| trading-system | 377 | 0 / 0 / 0 |
| trading-labs | 287 | 0 / 0 / 0 |
| memory-layout-lab | 10 | 0 / 0 / 0 |
| Полный clean build | **674** | **0 / 0 / 0** |

Clean build PASS: 72 executed tasks. Boxed и primitive A/B отдельно по 104 tests PASS.
Book/generic/SBE JMH compilation PASS, benchmarks не запускались.
verifySbeDependencies PASS: Agrona tool/quotes 2.6.1, Aeron/SBE runtime 2.4.0.

На скомпилированном jar выполнен JDK jdeps. Все org.hft.orders classes зависят только
от JDK и других orders classes; lifecycle/journal не ссылаются на orderentry/examples.
Ни один application class вне examples не зависит от examples. Это проверка class
dependencies данной сборки, без утверждений о dynamic reflection loading.

Logical FIX demo PASS: CumQty60, LeavesQty0, canceled40, duplicateApplied=false,
deterministicReplayMatches=true. Все прежние literal FIX/OUCH codec tests прошли.

## R1–R4

Для каждой конфигурации выполнены два чистых run на 10 000 исходных шагов.
Exact structural/canonical replay и independent oracle PASS. Полные readable state,
counters и SHA-256 дополнительно совпали с сохранённой версией до этих изменений.

| Run | Events | Own fills | SHA-256 |
|---|---:|---:|---|
| R1 FIFO / faults OFF | 42506 | 102 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 Pro-Rata / OFF | 42506 | 102 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 FIFO / ON | 42529 | 102 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 Pro-Rata / ON | 42529 | 102 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

Итоговые position −100, cash 2003132 и MTM 3132 half-tick×share; independent ledger
совпадает. Типы FIX cumulative reports не входят в native-update E2E journal этих
сценариев, поэтому их переименование не изменило canonical hashes.
SHA-256 проверены по фактическим generated canonical bytes.

## Evidence и ограничения

[Clean build](clean-build.log), [дополнительные checks/demo](additional-checks.log),
[JUnit counts](test-counts.csv), [compiled dependencies](class-dependencies.txt),
[R1](R1.state.txt), [R2](R2.state.txt), [R3](R3.state.txt), [R4](R4.state.txt)
и соответствующие .sha256 лежат рядом с этим отчётом.

Source/API names обновлены без compatibility wrappers. Старые imports и Gradle
project names требуют миграции; active docs/runners обновлены. После rename в IDEA
нужен Reload All Gradle Projects. Исторические отчёты отражают прежние имена.
Гарантии протоколов/симуляции не расширялись: реальные FIX/SoupBinTCP sessions,
binary OUCH hop внутри E2E и performance guarantees здесь не проверяются.
