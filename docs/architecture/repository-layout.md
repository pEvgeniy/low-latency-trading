# Структура проекта: система отдельно, лабы отдельно

Три Gradle-модуля в одном workspace. Trading-system и trading-labs — независимые
программы со своими исходниками, tests и classpaths. Root build только агрегирует checks.

```text
low-latency-trading/
├── trading-system/
│   ├── src/main/java/org/hft/
│   │   ├── engine/            # Netty runtime/config; прежний offline runtime; cli/ entry point
│   │   ├── concurrent/        # только прежние offline queues
│   │   ├── orderbook/         # системная книга
│   │   ├── orders/
│   │   ├── marketdata/itch/
│   │   ├── marketdata/binance/ # новый WSS/HTTPS/JSON adapter
│   │   ├── orderentry/fix/
│   │   ├── orderentry/ouch/
│   │   ├── risk/
│   │   ├── gateway/
│   │   ├── matching/
│   │   ├── strategy/
│   │   └── simulation/
│   └── src/test/java/org/hft/simulation/ # системные tests
├── trading-labs/
│   ├── src/main/java/org/hft/
│   │   ├── concurrent/
│   │   ├── marketdata/        # учебные quote exercises
│   │   └── experiments/      # orderbook, itch, fix, ouch, risk, gateway, matching, strategy
│   ├── src/test/java/        # прежние unit/component tests
│   ├── src/jmh/java/         # book JMH (bookJmh source set)
│   ├── concurrency/
│   ├── jvm/
│   ├── transport/
│   ├── docs/                 # учебные контракты
│   └── gradle/               # experimental build configurations
├── memory-layout-lab/        # JOL/event storage; использует только учебную queue
└── docs/                     # roadmap, learning log, decisions, reports и archives
```

## Границы

LLT-025.2: main `TradingEngineMain` запускает `TradingApplication`: один venue adapter
(Coinbase Exchange L3 / Binance Spot L2 / Bybit Spot L2), один owner EventLoop, отдельный PaperSession.
Общий transport — `marketdata.transport`, protocols — `marketdata.coinbase/binance/bybit`,
simulated state — `paper`. Default FIXTURE_PAPER. Новые dependencies/modules не добавлены.
[Текущая архитектура и CLI](../experiments/trading-system/2026-11-14-paper-runtime/README.md).

LLT-025.1: `trading-system` также является Gradle application (`run`, `installDist`),
main class `org.hft.engine.cli.TradingEngineMain`. Новое ТЗ использует один Netty EventLoop
и multi-instrument L2; Netty4.2.20.Final/Jackson2.20.2 добавлены только в system.
Новых Gradle modules нет. Старый queue runtime остаётся explicit offline scenario.
[Текущий runtime](../experiments/trading-system/2026-11-14-netty-runtime/README.md).
[Текущие packages и границы](trading-engine-packages.md).

- В системе собственные runtime components и E2E tests, нет lab demos, fixtures,
  исторических component suites или JMH/A-B. Domain — JDK-only, application runtime — Netty/Jackson.
  Protocol fixtures для нового Binance adapter принадлежат самой системе.
- Labs имеют собственные versions компонентов. Учебные implementations восстановлены
  из исходного Git tree; изменены только package учебной книги и imports.
- System book — org.hft.orderbook, lab book — org.hft.experiments.orderbook.
  Main jars не содержат пересекающихся FQCN. System не импортирует experiments.
- Нет project dependencies между system/labs, общих sources, aliases, symlinks,
  shared test output или автоматического обновления одной версии из другой.
- Перенос результата lab в систему — отдельная согласованная задача. Системные
  изменения проверяются собственными system tests; lab tests не заменяют их.
- Memory-layout-lab зависит от учебной queue из labs, не от системы.

verifyIsolation входит в check обоих модулей. Он запрещает ProjectDependency и
source/classpath files вне своего модуля внутри репозитория. Проверен отрицательный
случай с injected labs→system dependency. Build task graph одного не запускает задачи другого.

## Команды

```powershell
# Система
.\gradlew.bat :trading-system:build
.\gradlew.bat :trading-system:simulationDemo
# Учебные лабы
.\gradlew.bat :trading-labs:build
.\gradlew.bat :trading-labs:testBook :trading-labs:testFix :trading-labs:testItch
.\gradlew.bat :trading-labs:testOuch :trading-labs:testRisk :trading-labs:testGatewayControl
.\gradlew.bat :trading-labs:testMatching :trading-labs:testStrategy
.\gradlew.bat :trading-labs:fixLifecycleDemo
# Все независимые проверки
.\gradlew.bat clean build
```

Focused lab tasks фильтруют собственный test output, не создают component source roots.
Учебные FIX tracker/mock exchange, MatchingExchange и MarketDataOutputAdapter принадлежат labs.
В системе публикация matching events использует stateless MatchingMarketData.

## Benchmarks и dependency isolation

```powershell
.\gradlew.bat :trading-labs:bookJmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses
.\gradlew.bat :trading-labs:testBoxedBook :trading-labs:testPrimitiveBook
.\gradlew.bat :trading-labs:verifySbeDependencies
```

Book JMH/A-B — trading-labs/gradle/book-benchmarks.gradle.kts, task bookJmh.
Generic JVM JMH — task jmh. Frozen source snapshots не редактируются; package
меняется только в generated lab A/B source. Main sources не переключаются.
JMH не запускается в test/build. Aeron/SBE Agrona2.4.0 и quote exercises2.6.1
сохраняют isolated classpaths; book pipeline использует только собственные lab classes.

LLT-024.2 по отдельному прямому запросу добавляет `performance`, `performanceTest`
и `performanceJmh` source sets в trading-system. Это system performance tooling,
не перенос lab suites или shared sources. LLT-025.1 добавил Netty/Jackson в application main;
HdrHistogram/Aeron/Agrona/JMH находятся только в opt-in measurement graph.
`testPerformance` входит в system check; сами измерения запускаются отдельно.
[Контракт и команды](../experiments/trading-system/performance/README.md).

## История

Ошибочное объединение labs/system и последующие исправления зафиксированы в ADR,
learning log и reports. Предыдущие configs и source copies сохранены в docs/archive.
Raw results/source snapshots/checksum manifests не переписывались.

[ADR0003](../decisions/0003-independent-labs-and-system.md) ·
[Проверка разделения](../experiments/trading-system/2026-11-12-labs-system-separation/verification.md).
