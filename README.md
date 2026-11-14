# Java Low-Latency Trading Systems

В одном репозитории находятся самостоятельная торговая система и учебные лабораторные.
У них отдельные исходники, tests, packages и classpaths. Между trading-system и
trading-labs нет project dependencies, shared source roots или автоматической синхронизации.

| Хочу | Где смотреть |
|---|---|
| Запустить и изучить систему | [trading-system](trading-system/README.md) |
| Учиться, экспериментировать, запускать lab demos/JMH | [trading-labs](trading-labs/README.md) |
| Исследовать JOL и event storage | [memory-layout-lab](memory-layout-lab/README.md) |
| Найти roadmap, контракты и историю обучения | [docs](docs/README.md) |

## Система

Bybit добавлен как третий адаптер: [Spot L2, config и live-проверка](docs/experiments/trading-system/2026-11-14-bybit-runtime/README.md).
По-прежнему одна выбранная биржа на процесс; Binance/Coinbase сохранены.

LLT-025.2: [выбор одной venue, Coinbase L3 / Binance L2 и paper execution](docs/experiments/trading-system/2026-11-14-paper-runtime/README.md).
По умолчанию `.\gradlew.bat :trading-system:run` запускает offline Coinbase FIXTURE_PAPER.
LIVE_PAPER / LIVE_SHADOW выбираются явно; реальная отправка заявок отсутствует.
Coinbase FULL/L3 требует Exchange market-data key; authorized live пока не проверен без ключа.
Distribution: `:trading-system:installDist`. Прежние LLT-025.1 tests и simulation сохранены.

```powershell
.\gradlew.bat :trading-system:build
.\gradlew.bat :trading-system:simulationDemo
```

Начните с [SimulationDemo](trading-system/src/main/java/org/hft/simulation/SimulationDemo.java),
затем [TradingSimulation](trading-system/src/main/java/org/hft/simulation/TradingSimulation.java).
Это полный deterministic E2E cycle одной JVM: market data → book → strategy → risk →
gateway → matching → executions/accounting. Компоненты принадлежат системе.

## Учебные лабы

```powershell
.\gradlew.bat :trading-labs:build
.\gradlew.bat :trading-labs:testBook :trading-labs:testFix
.\gradlew.bat :trading-labs:fixLifecycleDemo
# Только компиляция измерительных harness, без запуска benchmarks
.\gradlew.bat :trading-labs:bookJmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses
.\gradlew.bat :trading-labs:testBoxedBook :trading-labs:testPrimitiveBook
```

Завершённые labs и их прежние tests находятся в labs. Учебные implementations имеют
собственный namespace org.hft.experiments, включая учебную книгу. System imports там нет.
Результат эксперимента переносится в систему только отдельной согласованной задачей;
изменение lab не меняет систему и наоборот.

## Общая проверка

Нужен JDK21; используется Gradle Wrapper. В Linux/macOS — ./gradlew.

```powershell
.\gradlew.bat clean build
```

Root build агрегирует проверки независимых модулей. verifyIsolation в system/labs
запрещает project dependencies и использование чужих source/classpath files.
Build не запускает benchmarks. JOL module использует учебную queue из labs, не систему.

[Карта структуры](docs/architecture/repository-layout.md) ·
[Правила работы](AGENTS.md) · [Learning log](docs/learning-log.md) ·
[Проверка разделения](docs/experiments/trading-system/2026-11-12-labs-system-separation/verification.md).

Исторические raw results, source snapshots и checksum manifests сохранены.
Команды в старых отчётах относятся к структуре на момент их запуска.
