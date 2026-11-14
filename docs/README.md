# Карта документации

Начните с [главного README](../README.md) и [карты исходников](architecture/repository-layout.md).

| Раздел | Что читать |
|---|---|
| [Полное руководство](project-guide.md) | Архитектура, roadmap, контракты книги (§7), измерения (§8), формат обучения (§9) |
| [Learning log](learning-log.md) | Пройденные задачи, review и выводы |
| [Текущая структура и границы](decisions/0003-independent-labs-and-system.md) | Границы модулей и причины разделения |
| [Benchmarks](benchmarks) | Book baseline/A/B, JVM и event-storage измерения |
| [Experiments](experiments) | Контракты labs, команды, анализ и raw results |
| [Research](research) | Исследования и разбор материалов |
| [Исходный roadmap](Java_Low_Latency_HFT_Roadmap_v1.0.md) | Исторический документ; его статусы сохранены |

[Trading system: текущие runs, correctness и структура](experiments/trading-system/README.md).
[Linux VM: SSH, каталоги и запуск](environment/linux-vm.md).
[LLT-024.2: performance harness и воспроизведение](experiments/trading-system/performance/README.md).

## Эксперименты по темам

| Тема | Точки входа |
|---|---|
| JMM и publication | [Message passing](experiments/message-passing/README.md), [store buffering](experiments/store-buffering/README.md), [message slot](experiments/message-slot/README.md), [snapshot publication](experiments/market-data-snapshot/README.md) |
| Lock-free структуры | [ABA](experiments/aba/README.md), [Treiber ABA](experiments/treiber-aba/README.md), [linearizability](experiments/linearizability/README.md), [CAS contention](experiments/cas-contention/README.md) |
| Очереди | [SPSC](experiments/spsc-ring-buffer/README.md), [MPSC](experiments/mpsc-ring-buffer/README.md), [latency](experiments/spsc-latency/README.md), [contention](experiments/mpsc-contention/README.md), [backpressure](experiments/backpressure/README.md) |
| Библиотеки очередей | [Disruptor](experiments/disruptor/README.md), [Agrona](experiments/agrona/README.md), [JCTools](experiments/jctools/README.md), [сравнение transport](experiments/transport-comparison/README.md) |
| JVM и CPU | [Layout](experiments/memory-layout/README.md), [false sharing](experiments/false-sharing/README.md), [JIT](experiments/jvm-jit/analysis.md), [CPU placement](experiments/cpu-placement/README.md), [scheduler](experiments/scheduler-jitter/README.md), [kernel noise](experiments/kernel-noise/README.md), [virtual memory](experiments/virtual-memory/README.md) |
| Сеть и codec | [UDP](experiments/udp-market-data/README.md), [TCP](experiments/tcp-market-data/README.md), [UDP wait](experiments/udp-wait/README.md), [UDP loss](experiments/udp-loss/README.md), [Netty](experiments/netty-udp/README.md), [Aeron IPC](experiments/aeron-ipc/README.md), [Aeron UDP](experiments/aeron-udp/README.md), [SBE](experiments/sbe-codec/README.md) |

## Как читать результаты

LLT-018.1: [Network-to-book pipeline и измерения](experiments/book-pipeline/README.md).
LLT-018.2: [Multicast и application recovery](experiments/multicast-recovery/README.md).

В каталоге эксперимента `README.md` описывает контракт и запуск, `analysis.md`
(если есть) — интерпретацию. `run-*`, `raw`, `verification` и `sources` содержат
свидетельства конкретного запуска. Сохранённые копии `.java` в этих каталогах — архив,
актуальный код находится в модулях из карты исходников.

Raw results, source snapshots и checksum manifests не перемещаются при реорганизации.
Исторические команды могут содержать старые пути; актуальные task owners указаны
в [карте структуры](architecture/repository-layout.md#команды-из-корня).
