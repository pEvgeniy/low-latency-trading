# Проверка структуры — 12 ноября 2026

## Что исправлено

В проекте три Gradle-модуля:

| Модуль | Роль | Tests в полном build |
|---|---|---:|
| `trading-simulation` | Весь trading code, component tests, E2E, book JMH | 377 |
| `trading-labs` | Очереди/quote exercises, concurrency/JVM/transport experiments | 287 |
| `memory-layout-lab` | JOL и event-storage exercises | 10 |
| Всего | | **674** |

В trading module один `src/main/java`, один `src/test/java`; JMH отдельно в
`src/jmh/java`. Внутри одного `org.hft` дерево пакетов по ответственности:
orderbook, orders, marketdata.itch, protocol.ouch, risk, gateway, matching,
strategy, simulation. Пакет org.hft.orderbook сохранён.

Компоненты компилируются один раз, другие модули получают один jar через dependency.
Удалены из активной сборки components roots и семь отдельных trading lab source sets.
Модули trading-orderbook и trading-market-data больше не включаются в settings.
Book sources/tests/JMH находятся в trading-simulation; queues/pipeline exercises
и их tests — в trading-labs. Совместимость старых имён модулей не имитируется.

Main trading source: 77 Java files; test: 31 Java files. Package declarations
совпадают с путями, дубликатов FQCN нет. Trading jar не содержит
org.hft.experiments.* или test-only MatchingExchange/MockOrderGateway.
Бизнес-правила при этой реорганизации не менялись.

JDK-only trading main не зависит от labs. Domain orderbook не импортирует
protocol/transport/simulation packages. Source-set isolation Aeron/SBE/Agrona
сохранена и проверена. На compile classpath queueBaselineTest явно добавлен
labs main output, поскольку baseline queue теперь принадлежит этому же модулю.

## Фактические команды

JDK Corretto 21.0.4, Gradle Wrapper 9.6.0, Windows; JAVA_HOME задан только в процессе.

```powershell
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-simulation:testBoxedBook :trading-simulation:testPrimitiveBook :trading-simulation:jmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses --console=plain
.\gradlew.bat :trading-simulation:simulationDemo :trading-simulation:fixLifecycleDemo --console=plain
```

- Финальный clean build PASS: 72 executed tasks, 674 tests, failures/errors/skipped 0.
- Boxed A/B: 104 tests PASS; primitive A/B: 104 tests PASS, отдельно от этих 674.
- Book/generic/SBE JMH harness compilation PASS; benchmarks не запускались.
- verifySbeDependencies PASS: Agrona tool/quotes 2.6.1, Aeron/SBE runtime 2.4.0.
- R1–R4, по два чистых run на config, exact replay/oracles PASS.
- Logical FIX demo PASS: CumQty60, LeavesQty0, canceled40; duplicate false, replay true.
- git diff --check PASS.

В первом clean run существующий Aeron test завершился ошибкой
`Did not exhaust publication window while paused`; отдельный повтор прошёл.
Его код не менялся, причина единичного failure не установлена.
Во втором run обнаружен и исправлен compile classpath queueBaselineTest после
переноса baseline очереди в labs. Логи обоих failures сохранены рядом с финальным PASS.

## Проверка поведения и hashes

Для всех четырёх run полный readable state/counters из demo сравнён с сохранёнными
результатами до реорганизации. Все строки до SHA256 совпали exactly: книги,
position/cash/MTM, quantities, risk, gateway, timestamps и counters не изменились.
Обе повторные симуляции после реорганизации совпали также структурно и по canonical bytes.

Canonical serializer включает полные Java type names. Поэтому переименование
packages закономерно изменило hashes, при неизменных economic results:

| Run | SHA-256 после реорганизации |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

Для каждого файла SHA-256 дополнительно проверен по фактическим canonical bytes.
Canonical snapshots генерируются в `build/reports/simulation`; readable state и
hash files сохранены в [evidence](verification/structure-2026-11-12/).

## Сохранённые артефакты

- [Финальный clean build](verification/structure-2026-11-12/clean-build.log).
- [JUnit counts](verification/structure-2026-11-12/test-counts.csv).
- [A/B и compilation checks](verification/structure-2026-11-12/extra-checks.log).
- [Demo](verification/structure-2026-11-12/demo.log).
- [Первый failure](verification/structure-2026-11-12/clean-build-attempt-1.log),
  [второй failure](verification/structure-2026-11-12/clean-build-attempt-2.log).

Прежние конфиги сохранены в docs/archive/2026-11-12-project-structure и не участвуют
в сборке. Historical raw results/source snapshots/checksum manifests не переписывались.
Контракты компонентов и текущие commands обновлены. В IDEA после изменения Gradle
структуры нужен Reload All Gradle Projects, чтобы удалить старые imported source roots.
