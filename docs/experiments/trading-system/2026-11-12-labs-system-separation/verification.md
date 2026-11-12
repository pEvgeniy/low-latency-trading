# Независимые labs и система — 12 ноября 2026

## Исправление ownership

Предыдущее объединение учебных suites и components в trading-system не соответствовало
намерению пользователя. Завершённые лабы теперь имеют собственные implementations,
tests, fixtures, demos и benchmarks в trading-labs. Система имеет отдельные runtime
components и собственные system integration/scheduler tests. Между ними нет dependencies.

96 Java files восстановлены из исходного Git tree. Для каждого файла проверено
точное совпадение содержимого после единственной допустимой замены namespace:
org.hft.orderbook → org.hft.experiments.orderbook. Это сохраняет lab algorithms/contracts
и не допускает пересечения class names с системной книгой.
Остальные учебные packages org.hft.experiments.* сохранены.

Исторические lab tests снова проверяют lab versions. Adapted copies учебных suites,
fixtures, demos и benchmark setup исключены из system и сохранены в новом архиве
docs/archive/2026-11-12-system-lab-separation. В system остались 33 собственных tests.
Учебные stateful output adapters не используются runtime системой: публикация
отображается stateless MatchingMarketData без собственного book/tracker/history.

## Проверка

JDK Corretto21.0.4, Gradle Wrapper9.6.0, Windows; JAVA_HOME только в процессе.

```powershell
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-labs:testBoxedBook :trading-labs:testPrimitiveBook :trading-labs:bookJmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses :trading-labs:fixLifecycleDemo :trading-system:simulationDemo --console=plain
```

| Владелец | Tests | Failures / errors / skipped |
|---|---:|---|
| trading-labs | 631 | 0 / 0 / 0 |
| trading-system | 33 | 0 / 0 / 0 |
| memory-layout-lab | 10 | 0 / 0 / 0 |
| Clean build | **674** | **0 / 0 / 0** |

Clean build PASS:74 executed tasks, включая verifyIsolation для обоих модулей.
Lab boxed/primitive A/B отдельно по104 tests PASS. Book/generic/SBE JMH compilation
PASS; benchmarks не запускались. Frozen A/B sources не изменены: package заменяется
только при подготовке generated lab source. Agrona2.4.0/2.6.1 effective classpaths PASS.

Учебный FIX demo из labs PASS: CumQty60, LeavesQty0, canceled40, dedup/replay PASS.
Системный R1–R4 replay PASS: по10000 исходных шагов, два чистых запуска на config.
Полные readable states/counters и SHA-256 совпали с предыдущим system run:

| Run | SHA-256 |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

SHA проверены по фактическим canonical bytes. System behavior и accounting не изменились.

## Изоляция

- Source roots и compile/runtime classpaths всех source sets остаются внутри владельца
  либо ссылаются на external libraries. ProjectDependency в system/labs запрещены.
- Main jars не содержат ни одного общего FQCN; system jar не содержит experiments/examples.
- Независимые build task plans не содержат задач другого модуля.
- В отдельном Gradle invocation через init script намеренно добавлена labs→system dependency.
  verifyIsolation отклонил её с `must not depend on another project` — ожидаемый FAIL.
  Реальные build scripts этой зависимостью не изменялись.
- Main/system tests не импортируют lab code; labs не импортируют system models и не
  используют system jar для book pipeline. JOL использует только учебную queue.

## Evidence

[Clean build](clean-build.log), [предварительные tests](initial-tests.log),
[A/B, compilation и demos](additional-checks.log), [JUnit counts](test-counts.csv),
[manifest восстановленных lab sources](restored-lab-sources.csv), [Git commit](restoration-source-commit.txt),
[system task plan](system-task-plan.log), [labs task plan](labs-task-plan.log),
[negative check](negative-isolation-check.log), [его init script](reject-project-dependency.init.gradle).
R1–R4 readable state и .sha256 сохранены рядом.

Изменения system components далее требуют собственных system tests. Lab tests не
заменяют их; перенос результатов обучения — отдельная согласованная задача.
Исторические source/raw/checksum archives сохранены, performance не измеряли.
