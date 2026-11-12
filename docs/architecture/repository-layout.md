# Исходники, зависимости и команды

## Модули

```text
low-latency-trading/
├── trading-orderbook/       # domain + tests + book JMH / A/B
├── trading-market-data/     # queues + quote pipelines + tests
├── trading-labs/
│   ├── concurrency/         # JMM, queue variants, library experiments
│   ├── jvm/                 # JIT, system effects, generic JMH
│   ├── transport/           # NIO, Netty, Aeron, SBE, comparison harness
│   ├── risk/                # pre-trade limits, atomic reservation, mock gateway
│   ├── gateway/             # admission/kill, rate budget, queues, reconciliation/reset
│   ├── matching/            # single-owner FIFO engine, independent output adapters, replay
│   ├── strategy/            # inventory-aware quotes, guarded lifecycle, matching simulation
│   └── gradle/              # build configuration by responsibility
├── memory-layout-lab/       # JOL + event storage
└── docs/                    # contracts, learning, results and archives
```

`trading-orderbook/main` зависит только от JDK. `trading-market-data` содержит
самостоятельные очереди и quote pipelines; прямой зависимости от книги сейчас нет.
`trading-labs` использует оба модуля. `memory-layout-lab` использует
`trading-market-data` для JOL текущей очереди. Опциональные layout tasks для
`@Contended` используют сгенерированный вариант из labs.

Java packages сохранены. Новые domain/application/infrastructure слои, интерфейсы
и бизнес-правила при переносе не добавлялись.

## Где искать задачу

| Ищу | Исходники | Gradle project / task |
|---|---|---|
| Книгу и её contracts | `trading-orderbook/src/main/java/org/hft/orderbook` | `:trading-orderbook:test` |
| Book model-based tests | `trading-orderbook/src/test/java/org/hft/orderbook` | `:trading-orderbook:test` |
| Book benchmarks | `trading-orderbook/src/jmh` | `:trading-orderbook:jmhClasses`, `jmh` с `-PjmhInclude=OrderBook` |
| Fastutil A/B | `trading-orderbook/build.gradle.kts`; frozen sources в docs | `:trading-orderbook:testPrimitiveBook` |
| SPSC/MPSC baseline | `trading-market-data/src/main/java/org/hft/concurrent` | `:trading-market-data:test` |
| Quote pipelines | `trading-market-data/src/main/java/org/hft/marketdata` | `:trading-market-data:test`, `agronaQuotesDemo` |
| JMM / ABA / backpressure | `trading-labs/concurrency/jmm` | `:trading-labs:testAba`, `testLinearizability`, `testBackpressure` |
| Instrumented queue variants | `trading-labs/concurrency/queues`; generated Java в build | `:trading-labs:testMpscContention`, `testContendedSpsc`, `testSpscLatency` |
| Agrona / Disruptor / JCTools labs | `trading-labs/concurrency/{agrona,disruptor,jctools}` | `:trading-labs:testAgrona`, `testDisruptor`, `testJctools` |
| JIT | `trading-labs/jvm/jit` | `:trading-labs:testJitLab`, `jitCompilationLab` |
| Scheduler / memory / kernel / topology | `trading-labs/jvm/system` | `:trading-labs:schedulerLabClasses`, `testSchedulerLab` |
| Generic JVM benchmarks | `trading-labs/jvm/benchmarks` | `:trading-labs:jmhClasses`, `jmh` |
| TCP / UDP / decoder / Netty comparison | `trading-labs/transport/network` | `:trading-labs:testSchedulerLab`, `prepareNettyUdpComparison` |
| Readable NIO / Netty examples | `trading-labs/transport/{nio,netty}` | `:trading-labs:testNioExamples`, `testNettyExamples` |
| Aeron | `trading-labs/transport/aeron` | `:trading-labs:testAeron`, `prepareAeronLab` |
| SBE schema / codec / tests / JMH | `trading-labs/transport/sbe` | `:trading-labs:testSbe`, `verifySbeDependencies`, `sbeJmhClasses` |
| SBE → L3 book, single-thread / SPSC, без метрик | `trading-labs/transport/book-pipeline` | `:trading-labs:testBookPipeline`, `bookPipelineDemo` |
| Network-to-book measurements | `trading-labs/transport/book-pipeline/src/metrics` | `:trading-labs:testBookPipelineMetrics`, `prepareBookPipelineMetrics` |
| Multicast / application recovery | `trading-labs/transport/book-pipeline/src/main` | `:trading-labs:multicastSmoke`, `recoverySmoke`, `testBookPipeline` |
| MoldUDP64 / ITCH byte decoder и bounded replay recovery | `trading-labs/transport/itch` | `:trading-labs:testItch` |
| FIX 4.4 own-order application lifecycle, mock exchange и journal | `trading-labs/transport/fix` | `:trading-labs:testFix`, `fixLifecycleDemo` |
| OUCH 5.0 binary codec и adapter к тому же own-order tracker | `trading-labs/transport/ouch` | `:trading-labs:testOuch` |
| Pre-trade risk и atomic exposure reservation | `trading-labs/risk` | `:trading-labs:testRisk` |
| Gateway control, kill/throttle и fail-closed recovery | `trading-labs/gateway` | `:trading-labs:testGatewayControl` |
| FIFO matching и L3/own-order output adapters | `trading-labs/matching` | `:trading-labs:testMatching` |
| Inventory-aware quotes и cash/MTM simulation | `trading-labs/strategy` | `:trading-labs:testStrategy` |
| Comparative queue harness | `trading-labs/transport/comparison` | `:trading-labs:testTransportBenchmark`, `transportPreflight` |
| JOL / event storage | `memory-layout-lab/src` | `:memory-layout-lab:test`, `run`, `eventStoreJmh` |

`schedulerLab` — сохранённое имя source set и tasks: оно компилирует связанные
system/network labs из двух физических каталогов. Их разделение по темам помогает
навигации и сохраняет существующий общий harness. Это не отдельный сетевой модуль.

## Сборка labs

Главный build script задаёт Java 21, общие зависимости и соответствие source sets
каталогам тем. Файлы в `trading-labs/gradle/` содержат настройки:

| Script | Ответственность |
|---|---|
| `concurrency.gradle.kts` | JMM experiments, correctness tests и launchers |
| `queue-variants.gradle.kts` | Counted MPSC, contended/timestamp SPSC, affinity |
| `transports.gradle.kts` | Library labs, comparison harness, NIO/Netty/Aeron examples |
| `itch.gradle.kts` | JDK-only MoldUDP64/ITCH lab + existing book, isolated correctness tests |
| `fix.gradle.kts` | JDK-only own-order lifecycle simulator, isolated tests/demo; без dependency на L3 book |
| `ouch.gradle.kts` | OUCH codec/native adapter + existing fixLab output; isolated golden/lifecycle tests |
| `risk.gradle.kts` | Fixed-point risk + existing fixLab tracker/journal; isolated accounting/concurrency tests |
| `gateway.gradle.kts` | GatewayControl + existing riskLab/fixLab; deterministic operational tests |
| `matching.gradle.kts` | JDK-only matching domain; adapters use existing orderbook/fixLab; `testMatching` |
| `strategy.gradle.kts` | Pure quotes + existing gateway/risk/fix/matching integration; `testStrategy` |
| `system.gradle.kts` | JIT, scheduler/system/network labs |
| `sbe.gradle.kts` | Generator, schema, codec, compatibility tests, book pipeline и SBE JMH |
| `jmh.gradle.kts` | Общие JVM / decoding benchmarks |

Source sets изолируют classpaths. В частности, Aeron/SBE runtime использует Agrona
2.4.0, основной quote channel — 2.6.1. SBE generator имеет отдельную configuration.
`verifySbeDependencies` проверяет эффективные classpaths, включая file dependencies.
`bookPipelineMetrics` использует тот же codec/book/queue и отдельно компилирует
существующий WorkerAffinity; JNA не добавлена в читаемый bookPipeline source set.

Baseline queue tests выполняются в market-data. Для инструментированных вариантов
labs повторно компилирует тот же исходный test package в `queueBaselineTest`;
вариант стоит первым на runtime classpath. Копий test sources нет.

## Совместимость команд

Старые пути `:trading-orderbook:testAeron`, `prepareAeronLab`, `schedulerLabClasses`
и прочие перенесённые lab tasks доступны через aliases в
`trading-orderbook/gradle/legacy-labs.gradle.kts`. Новые инструкции используют
`:trading-labs:...`; quote demo принадлежит `:trading-market-data:agronaQuotesDemo`.

Aliases перенаправляют выполнение задач. Выходные файлы и classpath manifests
находятся в `trading-labs/build`, а не в старом `trading-orderbook/build`.
Поддерживаемые runner scripts обновлены; raw и архивные source snapshots сохранены.
CLI task options вроде `--args` следует передавать самой задаче в новом модуле;
Gradle properties `-P...` доступны и при запуске alias.

Book A/B tasks и `-PjmhBookVariant=boxed|primitive` остаются у `trading-orderbook`.
Общий JMH для JVM/decoding принадлежит labs. Benchmarks не входят в `build`;
их нельзя запускать одновременно с unit tests или другой измерительной нагрузкой.
Старый `:trading-orderbook:jmh` без фильтра сохраняет запуск ArraySum через labs;
фильтры, содержащие `OrderBook`, запускают book harness. Для новых команд используйте
владельца benchmark и явный `-PjmhInclude`.
