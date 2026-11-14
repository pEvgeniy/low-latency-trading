# Trading system

Самостоятельная система с собственными market-data, book, order lifecycle, risk,
gateway, matching и strategy components. Она не зависит от trading-labs, не
компилирует lab sources и не использует учебные fixtures/demos/benchmarks.
Первоначальный порт опирался на ранее изученные решения; теперь версии развиваются отдельно.

## Запустить и прочитать

LLT-025.2: `TradingEngineMain` → `TradingApplication`, один Netty owner EventLoop.
Выбор одной venue и symbols через config: Coinbase Exchange L3, Binance Spot L2 или Bybit Spot L2.
[Bybit config и verification](../docs/experiments/trading-system/2026-11-14-bybit-runtime/README.md).
Default `FIXTURE_PAPER`; `LIVE_PAPER` — только локальные SIMULATED orders,
`LIVE_SHADOW` — только desired quotes. Authenticated real order-entry отсутствует.
Запуск: `.\gradlew.bat :trading-system:run` из корня workspace.
[Архитектура, конфиги, Coinbase credentials, recovery и проверка](../docs/experiments/trading-system/2026-11-14-paper-runtime/README.md).
Прежние NettyTradingRuntime tests, queued offline simulation и performance harness сохранены.

Packages: `engine` — lifecycle/config; `marketdata.transport` — общий public Netty transport;
`marketdata.binance` / `marketdata.coinbase` — protocol adapters;
`paper` — отдельные simulated orders/executions; `strategy/risk/gateway/orders` — прежние компоненты.
[Подробная карта](../docs/architecture/trading-engine-packages.md).

Для первого знакомства: [пошаговый сквозной тест и карта вызовов](docs/trading-flow-walkthrough.md).
Запуск с видимыми checkpoints:

```powershell
.\gradlew.bat :trading-system:tradingWalkthrough --console=plain
```

```powershell
.\gradlew.bat :trading-system:build
.\gradlew.bat :trading-system:simulationDemo
```

1. [SimulationDemo](src/main/java/org/hft/simulation/SimulationDemo.java) запускает R1–R4.
2. [TradingSimulation](src/main/java/org/hft/simulation/TradingSimulation.java) связывает компоненты и выполняет event loop.
3. [SimulatedTradingClient](src/main/java/org/hft/simulation/SimulatedTradingClient.java) владеет клиентскими book/lifecycle/risk/accounting.
4. [SimulatedExchange](src/main/java/org/hft/simulation/SimulatedExchange.java) владеет authoritative matching state.
5. [MatchingMarketData](src/main/java/org/hft/marketdata/MatchingMarketData.java) отображает matching results в public book events без своего mutable state.
6. [E2E tests](src/test/java/org/hft/simulation/TradingSimulationTest.java) и [scheduler tests](src/test/java/org/hft/simulation/SimulationSchedulerTest.java) проверяют систему.

## Структура

```text
src/main/java/org/hft/
├── engine/           # Netty runtime/config + прежние offline lifecycle/replay
│   └── cli/          # TradingEngineMain и конечный runtime demo
├── paper/            # отдельные SIMULATED orders, execution policies, fixture scenarios
├── concurrent/       # legacy offline RuntimeSpsc/RuntimeMpsc
├── orderbook/        # системная public L3 reconstruction и L2
├── orders/           # OwnOrder, normalized reports, lifecycle, journal
├── marketdata/       # InstrumentContext/router/metadata и публикация public events
│   ├── binance/      # WSS/HTTPS, JSON depth decoder, protocol fixtures
│   └── itch/         # decoding, sequencing, recovery, session lifecycle
├── orderentry/
│   ├── fix/          # FIX tags → OrderReport
│   └── ouch/         # OUCH bytes → OrderUpdate
├── risk/             # atomic pre-trade reservation
├── gateway/          # readiness, kill, throttling, reconciliation/reset
├── matching/         # системный authoritative matching engine
├── strategy/         # market making, quote management, accounting
└── simulation/       # scheduler, exchange/client, faults, oracle, demo
src/test/java/org/hft/engine/     # runtime/ownership/replay tests
src/test/java/org/hft/concurrent/ # queue correctness tests
src/test/java/org/hft/simulation/ # simulation/scheduler tests и walkthrough
```

Application main зависит от Netty4.2.20.Final/Jackson2.20.2; domain остаётся JDK-only.
Tests — прежний JUnit Jupiter. В main нет lab examples, JMH/A-B,
исторических учебных component suites или lab source roots. Все runtime components
принадлежат системе; imports org.hft.experiments и Gradle project dependencies запрещены.
orders принимает cumulative OrderReport и incremental OrderUpdate, не зависит от codecs.
Runtime API ограничен используемыми границами: OrderBook.apply/find/snapshot/checksum,
immutable L2 queries, MatchingEngine.apply и reconciliation с priced execution authority.
Risk account начинает с нулевой позиции; её меняют authoritative executions/recovery.
Неиспользуемые legacy helpers/overloads удалены из системы; lab APIs развиваются отдельно.

По прямому запросу LLT-024.2 добавлены отдельные opt-in `performance` и
`performanceJmh` source sets над системными runtime components. Они не входят в main jar
и не подключают labs. `testPerformance` входит в check; benchmarks при build не запускаются.
[Контракт, метрики и команды](../docs/experiments/trading-system/performance/README.md).

## Поток и границы

```text
External commands → scheduler → Exchange / MatchingEngine
                                  │ committed immutable outbox
                         market data / own reports
                                  ↓ scheduler
Client ITCH → local L3/L2 → Strategy / QuoteManager → Risk → Gateway
    ↑                                                │
    └────────────── scheduler / exchange receipt ─────┘
Own reports → OwnOrderTracker / Risk / Accounting → inventory feedback
```

Один Java process и один simulation writer. Клиент не читает mutable matching state;
exchange не изменяет client book/tracker. Все cross-boundary deliveries — через scheduler.
Два потока имеют разные sequence/identity: ITCH sequence не заменяет execution ID.
Idempotent command retransmission возвращает прежние reports, не повторяет matching.

Strategy pricing использует exogenous view клиентского book: собственные public IDs,
узнанные из acknowledgements, исключаются из pricing, полный reconstructed L3/L2 сохранён.
Все команды проходят atomic risk reservation и guarded gateway. Cancel сохраняет reserve
до authoritative Ack; UNKNOWN не означает locally rejected. Reconnect/good reconciliation
не возвращают ACTIVE без authorized reset.

## Determinism и проверки

Logical nanoseconds long, ordering `(time, enqueueSequence)`, без wall-clock поведения.
Запрещены scheduling в прошлое и overflow; bounded queue/event limit аварийно завершают
run fail-closed с диагностикой. Committed matching outbox сохраняется при publication failure.
Рекурсивного Strategy → Exchange → Strategy нет. Scheduler snapshot — diagnostic image,
не durable restart. Команда, отправленная до kill, может быть исполнена после kill.

Oracle сравнивают exact authoritative/reconstructed L3/FIFO/L2, quantities/counts/best/spread,
own-order/risk commitments и journal replay на согласованных delivery checkpoints.
Независимый BigInteger ledger складывает уникальные authoritative trades, ожидаемые
position/cash не берёт из production accounting; MTM mark — immutable market input.
Cash/MTM — half-tick×share, risk MONEY_SCALE=10000, комиссии0.

S1–S3, FIFO/Pro-Rata competition, duplicate/gap/delay, cancel/replace-fill races,
UNKNOWN/idempotent retry, kill/queued commands, failed/successful reconciliation,
authorized reset, session rollover и overflow проверяются системными tests.
R1–R4: 10000 исходных шагов, по два чистых run на config; exact state/canonical/SHA-256.

## Результаты и ограничения

[Runs и verification](../docs/experiments/trading-system/README.md).
Generated canonical files: build/reports/simulation. Новые сохранённые отчёты —
docs/experiments/trading-system/<дата>-<run>; исторические артефакты не переписываются.

Это in-memory deterministic baseline: один symbol/account, DAY limit orders,
trusted snapshot/reconciliation, finite histories. Full FIX/SoupBinTCP sessions,
binary OUCH hop внутри E2E, durable restart и реальные latency guarantees здесь не проверяются.
Logical delays не являются измеренной network latency. Performance этап не начинался.
