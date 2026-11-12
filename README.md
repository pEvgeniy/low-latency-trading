# Java Low-Latency Trading Systems Lab

Учебный проект по Java/JVM, concurrency и обработке market data.
Основная предметная модель — однопоточная реконструкция публичного L3 стакана одного инструмента.
В репозитории также собраны самостоятельные эксперименты с памятью, очередями и транспортом.

LLT-001 и LLT-002 завершены в согласованном объёме. Для книги `HashMap` — основной
baseline, fastutil — сохранённый эксперимент. Последующие labs включают JMM, SPSC/MPSC,
Disruptor, Agrona, JIT, TCP/UDP, Netty, Aeron и SBE. Их выполнение не означает
автоматического завершения остальных этапов roadmap.

## Где что находится

| Каталог | Содержимое |
|---|---|
| [trading-orderbook](trading-orderbook/README.md) | Книга, события, immutable snapshots, checksum, correctness tests и book JMH |
| [trading-market-data](trading-market-data/README.md) | SPSC/MPSC очереди, Disruptor/Agrona quote pipelines |
| [trading-labs](trading-labs/README.md) | Учебные эксперименты по темам concurrency, JVM и transport |
| [memory-layout-lab](memory-layout-lab/README.md) | JOL layout и heap/off-heap event storage |
| [docs](docs/README.md) | Контракты, обучение, исследования и сохранённые результаты |

Подробно: [карта исходников и Gradle tasks](docs/architecture/repository-layout.md).

## Сборка и тесты

Нужен JDK 21. Используется Gradle Wrapper; системный Gradle не требуется.
Если Java в `PATH` другой версии, задайте `JAVA_HOME` на JDK 21.

```powershell
.\gradlew.bat clean build
.\gradlew.bat :trading-orderbook:test
.\gradlew.bat :trading-market-data:test
.\gradlew.bat :trading-labs:check
```

В Linux/macOS используйте `./gradlew`. `build` запускает correctness tests,
но не запускает benchmarks и длительные performance experiments.

## Основные команды

```powershell
# Только компиляция измерительных harness, без измерений
.\gradlew.bat :trading-orderbook:jmhClasses :trading-labs:jmhClasses :trading-labs:sbeJmhClasses

# Проверка сохранённого fastutil-варианта на тех же tests
.\gradlew.bat :trading-orderbook:testPrimitiveBook

# Подготовка classpath для отдельных Aeron / Netty runners
.\gradlew.bat :trading-labs:prepareAeronLab :trading-labs:prepareNettyUdpComparison

# Проверка изоляции зависимостей SBE / Aeron
.\gradlew.bat :trading-labs:verifySbeDependencies
```

Измерения запускаются отдельно от tests: [методика и команды](docs/project-guide.md#8-performance-что-и-как-измерять).
Результаты в `docs/benchmarks` и `docs/experiments` описывают конкретные локальные запуски.
Пути внутри архивных run directories сохранены такими, какими были при измерении.

## Контракты и обучение

- [Архитектура и границы домена](docs/project-guide.md#2-архитектура-два-разных-типа-заявок).
- [Точный контракт OrderBook — LLT-001](docs/project-guide.md#7-llt-001--точное-техническое-задание-на-первую-задачу).
- [Roadmap](docs/project-guide.md#6-roadmap-инженерные-компетенции-и-exit-criteria).
- [Формат работы с Codex](docs/project-guide.md#9-как-учимся-с-codex): пользователь пишет основную бизнес-логику, Codex помогает с review и инфраструктурой.
- [Learning log](docs/learning-log.md) и [правила для агента](AGENTS.md).

Книга применяет внешние события `ADD`, `EXECUTE`, `CANCEL_PARTIAL`, `DELETE`, `REPLACE`.
Это реконструкция public market data; автоматического matching при crossed/locked book нет.
Основные принципы: correctness before latency, single writer, явные инварианты,
измерения до оптимизаций. Подключения к реальной торговле и credentials отсутствуют.

LLT-018.1: [Aeron IPC/UDP → SBE → L3 OrderBook](trading-labs/transport/book-pipeline/README.md)
в single-thread и SPSC вариантах; читаемый correctness-код и
[отдельный measurement harness](docs/experiments/book-pipeline/README.md).

LLT-018.2: [multicast 1→2 и deterministic snapshot/replay recovery](docs/experiments/multicast-recovery/README.md),
correctness без новых benchmarks.

LLT-019.1: [L3 → L2 projection и queue priority](trading-orderbook/README.md):
агрегаты уровней, best prices, spread и видимый quantity ahead из immutable L3 snapshot.

LLT-020.1: [MoldUDP64 + ITCH decoder и bounded replay recovery](trading-labs/transport/itch/README.md)
на synthetic byte packets, без UDP sockets и benchmarks.

LLT-020.2: в той же лабораторной — GLIMPSE-style late join, A/B arbitration и явный
session lifecycle; exact L3/FIFO/L2 checks и атомарный bootstrap без новых benchmarks.

LLT-021.1: [FIX 4.4 own-order lifecycle simulator](trading-labs/transport/fix/README.md):
logical adapter, independent mock exchange, cancel/replace races и execution journal;
отдельно от public L3 book, без FIX session engine и benchmarks.

LLT-021.2: [OUCH 5.0 binary codec и own-order lifecycle](trading-labs/transport/ouch/README.md):
golden bytes, incremental accounting, replace chains, retransmission и reconciliation
на том же tracker/journal, без SoupBinTCP и benchmarks.

LLT-022.1: [Pre-trade risk и atomic exposure reservation](trading-labs/risk/README.md):
fixed-point limits, replace/fill accounting, send uncertainty и synchronized shared-budget tests.

LLT-022.2: [Gateway control и fail-closed operations](trading-labs/gateway/README.md):
kill/mass cancel, общий Token Bucket, bounded queue/deadlines и authorized reconciliation reset.

LLT-023.1: [Single-threaded FIFO matching engine](trading-labs/matching/README.md):
resting-price trades, atomic Cancel/Replace, независимые L3/own-order adapters и deterministic replay.

LLT-023.2: в той же [matching lab](trading-labs/matching/README.md#llt-0232--pro-rata-и-pluggable-policies)
добавлены FIFO/Pro-Rata allocation policies, integer rounding с FIFO residual и BigInteger oracle.

LLT-023.3: [Inventory-aware market making strategy](trading-labs/strategy/README.md):
half-tick quotes, Cancel/Ack/New, прежний guarded gateway и risk reservations,
matching-only executions, cash/MTM/markout accounting и deterministic S1–S3 replay.
