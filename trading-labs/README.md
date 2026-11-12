# Лабораторные

Этот модуль содержит учебные experiments, readable examples и измерительные harness.
Они сгруппированы по теме; Java packages и source-set isolation сохранены.

| Тема | Каталоги |
|---|---|
| [Concurrency](concurrency/) | `jmm`: publication/ABA/CAS/backpressure; `queues`: instrumented SPSC/MPSC и affinity; `agrona`, `disruptor`, `jctools`: library labs |
| [JVM](jvm/) | `jit`: compiler experiments; `system`: scheduler/kernel/memory/topology; `benchmarks`: generic JVM JMH |
| [Transport](transport/) | `network`: TCP/UDP/Netty/decoding; `nio`, `netty`: readable examples; `aeron`: IPC/UDP; `sbe`: schema/codec; `comparison`: queue harness |
| [Risk](risk/README.md) | fixed-point limits, atomic reservations, own-order accounting и mock gateway |
| [Gateway](gateway/README.md) | admission/kill, token bucket, priority cancels, queue и explicit recovery |
| [Matching](matching/README.md) | single-owner FIFO limit book, Cancel/Replace, L3/own-order outputs и replay |
| [Strategy](strategy/README.md) | inventory-aware quotes, guarded quote lifecycle и matching-based cash/MTM replay |

Внутри темы `src/<role>/java` содержит исходники. Соответствие старых имён
source sets физическим каталогам явно задано в [build.gradle.kts](build.gradle.kts).
Подробные настройки разделены по файлам в [gradle](gradle/).

```powershell
# Correctness tests, без performance experiments
.\gradlew.bat :trading-labs:check

# Компиляция harness без запуска JMH
.\gradlew.bat :trading-labs:jmhClasses :trading-labs:sbeJmhClasses

# Отдельные проверки и подготовка runners
.\gradlew.bat :trading-labs:testSbe :trading-labs:verifySbeDependencies
.\gradlew.bat :trading-labs:prepareAeronLab :trading-labs:prepareNettyUdpComparison
```

- [Карта задач и зависимостей](../docs/architecture/repository-layout.md).
- [Контракты и результаты экспериментов по темам](../docs/README.md#эксперименты-по-темам).
- Readable examples: [NIO](transport/nio/src/examples/README.md),
  [Netty](transport/netty/src/examples/README.md), [Aeron](transport/aeron/src/examples/README.md).
- [LLT-018.1: network-to-book pipeline без метрик](transport/book-pipeline/README.md),
  correctness: `:trading-labs:testBookPipeline`, demo: `:trading-labs:bookPipelineDemo`.
- [LLT-018.1 measurements](../docs/experiments/book-pipeline/README.md): отдельные
  `bookPipelineMetrics` sources; подготовка: `:trading-labs:prepareBookPipelineMetrics`.
- [LLT-020.1: MoldUDP64/ITCH byte replay и bounded recovery](transport/itch/README.md),
  correctness: `:trading-labs:testItch`; sockets и benchmarks отсутствуют.
- [LLT-021.1: FIX 4.4 own-order lifecycle](transport/fix/README.md),
  correctness: `:trading-labs:testFix`, demo: `:trading-labs:fixLifecycleDemo`.
  Logical messages и journal, без FIX TCP/session/resend engine и JMH.
- [LLT-021.2: OUCH 5.0 codec и own-order lifecycle](transport/ouch/README.md),
  correctness: `:trading-labs:testOuch`; reuse fixLab tracker/journal, без SoupBinTCP/JMH.
- [LLT-022.1: Pre-trade risk и atomic reservation](risk/README.md),
  correctness: `:trading-labs:testRisk`; synchronized shared budget, без benchmarks.
- [LLT-022.2: Gateway Control](gateway/README.md), correctness:
  `:trading-labs:testGatewayControl`; fail-closed states и deterministic concurrency tests.
- [LLT-023.1: FIFO matching engine](matching/README.md), correctness:
  `:trading-labs:testMatching`; отдельная matching book, L3/own-order adapters и exact replay.
  LLT-023.2: pluggable FIFO/Pro-Rata allocation внутри уровня, independent BigInteger oracle
  и тот же replay под обеими policies; прежний engine и adapters сохранены.
- [LLT-023.3: Inventory-aware strategy](strategy/README.md), correctness:
  `:trading-labs:testStrategy`; half-tick quotes, existing risk/gateway и реальные matching fills.

Benchmarks запускаются отдельно от tests. Generated Java остаётся в `build/`;
SBE generator не входит в codec runtime. Aeron/SBE сохраняют Agrona 2.4.0,
основной quote channel использует 2.6.1.
