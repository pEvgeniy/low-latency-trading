# LLT-018.1 — измерение Network-to-Order-Book Pipeline

[Чистый correctness pipeline](../../../trading-labs/transport/book-pipeline/README.md)
сохранён без instrumentation. По последующему запросу «ладно продолжай» добавлен
отдельный `bookPipelineMetrics` source set и standalone runner.
Измерительные запуски не входят в test/check/build.

## Эксперимент

Гипотеза: отдельный book thread добавляет очередь и межпоточный переход;
выгода от разгрузки receiver зависит от transport, нагрузки и стоимости книги.
Проверяем четыре конфигурации: IPC/single, IPC/SPSC, UDP-loopback/single,
UDP-loopback/SPSC, при nominal 100K msg/s и unpaced, по пять fresh JVM.
Ожидаемые наблюдения — queue-hop distribution, receiver/book CPU, throughput
и tails; критерия «обязательного ускорения» нет. Отвергаем прогон при неполном
replay, ошибке worker, несовпадении exact snapshot или checksum.

В каждом прогоне ровно 100000 событий `DeterministicFeed` (12500 циклов).
Это одинаковый synthetic stream с растущим residual book: ADD 3/8,
EXECUTE 2/8, CANCEL_PARTIAL/DELETE/REPLACE по 1/8. Конечная книга содержит
12500 заявок; по сторонам растут уровни. Это не fixed-size steady-state workload.
Для unpaced оставлены те же 100000 событий, чтобы не менять размер книги.

В каждой JVM два unpaced warmup replay того же размера, затем один measured
replay. Driver, queues, book и workers создаются заново для каждой фазы;
JVM/JIT сохраняются. Нет explicit GC. Такой warmup не доказывает steady state;
JIT и GC могут влиять на tails короткой серии.

Всего 80 measured JVM: 4 pipelines × 2 rates × 2 instrumentation × 5 forks.
Порядок конфигураций меняется между forks. Correctness demo и unit tests выполняются
до серии; каждый measured replay дополнительно проверяется после traffic window.
Во время измерений Gradle tests/JMH/profiling не запускаются.

## Timestamp boundaries

Один `System.nanoTime` clock в одной JVM. Wire schema 18 и размер 50 bytes
не менялись: timestamps находятся в preallocated per-message sidecar array.
Sender публикует t0 через release-store до первого `Publication.offer`, обработчик
читает его через acquire-load. Это эксперимент для одной JVM, не cross-host protocol.

| Timestamp | Граница |
|---|---|
| t0 | Готовый SBE frame обёрнут buffer, перед первым offer; timestamp сохраняется через retries |
| t1 | Вход полного сообщения в FragmentHandler, только SEGMENTS |
| t2 | Закончен strict decode **и создание Event/BookEvent adapter**, только SEGMENTS |
| enqueue | Перед публикацией индекса payload slot в ready queue |
| consume | После успешного ready.poll, перед чтением slot и обработкой |
| validationStart | Непосредственно перед проверкой sequence |
| t3 | После sequence validation, непосредственно перед OrderBook.apply |
| t4 | Сразу после успешного OrderBook.apply |

Transport=t1−t0 включает offer retries, Aeron и ожидание callback. Для UDP
loopback добавляется локальный сетевой стек; это не NIC latency.
Decode/adapter=t2−t1 включает header/value validation и immutable event allocation.
Validation=t3−validationStart — только sequence check. Contextual domain validation
остаётся внутри book=t4−t3 вместе с изменением книги.

Для single receiver_dispatch=validationStart−t2. Для SPSC добавлены
handoff_wait=enqueue−t2 (Delivery construction, slot preparation и ожидание free slot),
queue_hop=consume−enqueue (включая ready.offer/poll и ожидание consumer),
receiver_dispatch=validationStart−consume (чтение slot и передача в apply).
Название receiver_dispatch сохранено и для book-thread dispatch.

Диагностические интервалы телескопически покрывают t4−t0 **для каждого сообщения**;
это проверяется тестом. Складывать p99 сегментов для получения p99 E2E нельзя.

Два режима запускаются в разных JVM:

- **E2E**: per-message timestamps только t0/t4; промежуточные segment clocks отключены.
- **SEGMENTS**: все границы выше; это diagnostic instrumented execution.

Lifecycle deadline checks, pacing clock, счётчики и запись samples также имеют
стоимость. E2E является минимально инструментированным из этих двух режимов,
а не оценкой полностью неинструментированного кода. Samples пишутся в массивы;
точные nearest-rank p50/p99/p99.9/max вычисляются сортировкой после workers.
Histogram library и overhead его обновлений в hot path не добавлялись.

## Pacing и очередь

100K/s — абсолютное расписание с шагом 10000ns. Sender spin-waits до target;
если опоздал, отправляет следующие события с catch-up. Он не сбрасывает расписание.
Обычный E2E отсчитывается от фактического t0; дополнительно `scheduled_e2e`
отсчитывается от target, чтобы видеть sender lateness и не скрывать задержку генератора.
Для unpaced этот столбец совпадает с E2E и отдельного schedule-смысла не имеет.
Correction не применяется; при backpressure sender не теряет и не пропускает события.

SPSC использует исходный `SpscRingBuffer`, capacity1024, ready/free ownership
как у чистого pipeline; metrics handoff добавляет только timestamp arrays.
Immutable Delivery, Event и BookEvent сохраняются, книга не оптимизировалась.
`failed_offers` — число наблюдений отсутствия free slot, а не число dropped events
или процент времени ожидания. Publication backpressure/admin/not-connected —
отдельные counters. Непрочитанные сообщения/ошибки не маскируются latency samples:
такой JVM run отклоняется и сохраняет stderr/частичные artifacts.

## CPU, allocations и verification

Per-worker ThreadMXBean CPU time, wall time и allocated bytes снимаются вокруг
traffic loop после setup/affinity/start gate; B/event — сумма workers / applied.
Decode records, immutable Order snapshots, maps и handoff Delivery входят в allocation.
Prepared feed/frames, queues, sample arrays, final verification/sort/CSV не входят.
Это **worker allocation**, а не full-process allocation и не allocation одной книги.
Process CPU и GC deltas отдельно включают driver/client/JIT/GC и coordinator;
process window слегка шире worker windows. CPU % worker = cpu_ns / wall_ns ×100,
не процент всей многопроцессорной машины.
У коротких Windows windows CPU-time deltas могут быть грубо квантованы: CPU/wall
ratio выше 100% не означает использование одним worker нескольких CPUs.
Такие ratios нужно читать с ограничениями [локального анализа](analysis.md).

Measured book использует текущий `OrderBook.apply`; instrumented sequence check
не дублирует domain rules. Fault tests сверяют freeze semantics с читаемым
BookReconstructor для gap/duplicate/malformed/domain-invalid frames. Exact state
и checksum сравниваются с direct replay после окна. Независимая модель книги
проверяется существующими OrderBookModelTest.

## Запуск Windows/x64

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\corretto-21.0.4'
.\gradlew.bat clean build :trading-labs:prepareBookPipelineMetrics
python docs/experiments/book-pipeline/run.py --output docs/experiments/book-pipeline/run-NEW
```

Runner выбирает по одному logical CPU трёх разных доступных SMT-capable physical
cores одного package/efficiency class. Topology читается текущим Windows API через
существующий helper из SPSC validation. Каждый worker закрепляется существующим
JNA WorkerAffinity, проверяющим mask и текущий CPU перед start gate.
Driver/client/JIT/GC и внешние процессы не закреплены; CPUs не изолированы.
Linux adapter здесь не добавлялся, а результаты относятся к Windows desktop.

Output directory должен быть новым. Сохраняются команды/stdout/stderr каждой JVM,
topology/environment/JDK/git state, source snapshots и SHA-256, runtime hashes,
verification XML/demo, raw results.csv и summary.csv/summary.md.
Сводка показывает медианы **показателей JVM**, а не pooled percentiles.
Новые запуски не переписывают архивные run directories.

[Анализ локального запуска](analysis.md).
