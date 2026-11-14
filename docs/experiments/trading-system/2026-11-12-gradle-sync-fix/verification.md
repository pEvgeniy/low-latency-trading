# Gradle Sync после разделения labs/system

12 ноября 2026. На screenshot пользователя Gradle Sync прекращался в
`trading-labs/build.gradle.kts:18`: отсутствующий project `:trading-orderbook`.
Settings содержит только trading-system, trading-labs и memory-layout-lab.

## Исправление

- Удалены зависимости labs на старые projects trading-orderbook/trading-market-data.
  Baseline components уже принадлежат собственным standard main/test roots labs.
- Старые component source sets заменены focused tasks над локальным test output:
  testBook/Itch/Fix/Ouch/Risk/GatewayControl/Matching/Strategy. Fix demo использует local main.
  Прежние scripts перенесены без изменений в новый архив
  `docs/archive/2026-11-12-lab-build-fix`, не подключаются к сборке.
- Queue variants читают исходники и tests из локальных roots, не удалённого market-data project.
- Book pipeline получает локальный main **output**, без main runtime dependencies:
  Agrona 2.6.1 quote exercises не попадает в SBE/Aeron Agrona 2.4.0 classpath.
- В 22 активных lab Java files imports/qualified references книги исправлены
  с org.hft.orderbook на org.hft.experiments.orderbook. Бизнес-логика не изменена.
- Включён существующий book-benchmarks script; main class JMH runner исправлен
  на org.openjdk.jmh.Main. Source snapshots и raw benchmark results не менялись.
- Walkthrough запускается обычной командой, временный configure-on-demand больше не нужен.

## Проверка на JDK 21

`JAVA_HOME=C:\Users\progg\.jdks\corretto-21.0.4`.

```powershell
.\gradlew.bat clean build --console=plain
```

BUILD SUCCESSFUL, 74 executed tasks. 675 JUnit cases: labs631, system34, layout10;
failures/errors/skipped0. Counts включают только Test tasks из clean-build graph,
без дополнительных повторных focused runs. verifyIsolation обоих модулей и
verifySbeDependencies PASS. [Лог](clean-build.log), [counts](clean-build-test-counts.csv).

Отдельно PASS все восемь focused tasks, bookJmhClasses/jmhClasses/sbeJmhClasses
и trading-system:tradingWalkthrough, без configure-on-demand.
[Лог](focused-tasks.log). Benchmarks не запускались, компилировались только harness.

IDE Reload Gradle Project непосредственно из UI не запускался. Проверена обычная
полная конфигурация и сборка Wrapper, на которой основан импорт проекта в IDE.
Java runtime системы не менялся; labs и system остаются независимыми.
