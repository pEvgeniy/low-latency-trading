# LLT-010.3 — MPSC transport comparison

Реализация Codex по прямому запросу: отдельные `transportBenchmark` и
`transportBenchmarkTest` source sets, без изменений production-кода.
Java 21, Windows, platform threads; Agrona 2.6.1, JCTools 4.0.7, Disruptor 4.0.0.

Из корня проекта в PowerShell (если Java 21 ещё не выбрана):

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\corretto-21.0.4"
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:transportPreflight --console=plain
.\gradlew.bat :trading-orderbook:transportBenchmark -PtransportOutputDir=docs/experiments/transport-comparison/run-001 --console=plain
```

Для повторения выбрать новый `run-002` и т.д. Runner атомарно отказывает,
если каталог уже существует; не перезаписывает предыдущие результаты.
`build` включает correctness tests harness, но не performance benchmark.
Отдельная проверка: `:trading-orderbook:testTransportBenchmark`.
Тесты, profiling и другие benchmark не запускать одновременно с измерениями.

Основной эксперимент: 4 транспорта × 1/2/4/8P × 2 отдельных JVM, последовательно;
seed 20261030 перемешивает 32 запуска. В каждой JVM 5 warmup + 10 measurement
trials по 10 млн сообщений суммарно, поровну между producers. Затем отдельно
4 JVM Agrona 4P с read limits 1/32 и теми же параметрами trials.
Для всех транспортов один consumer; closed-loop SPIN, без affinity и GC/heap tuning.
Обязательные Agrona `--add-opens` передаются child JVM явно.

Capacity Custom/JCTools/Disruptor — 1024 элемента. Agrona — 32 KiB data + trailer,
direct buffer, type1, payload16, little-endian: до1365 records по24байта без wrap
padding. Эти capacity не эквивалентны. JCTools создаёт один immutable Quote на
сообщение до retry. Disruptor использует `createMultiProducer`, один EventHandler,
BusySpinWaitStrategy и **maxBatchSize1**, включая 1P. Граф multicast не используется.

Workers/transport/validator/handler создаются до общего start gate. Elapsed —
`max(endNanos)-min(startNanos)` workers; входят payload generation, retry и
consumer validation. CPU/allocation counters снимаются самими workers чуть шире
таймера, GC — coordinator до gate и после done. Недоступные counters записываются
как `UNAVAILABLE`. CPU sum показывает затраченное worker CPU time; это не wall time.
Локальные FULL counters не измеряют внутренние CAS retries библиотек.

Consumer проверяет ID, unsigned sequence32, ask=bid+1, следующий sequence каждого
producer и итоговое количество. При первом нарушении trial падает; успешные
строки имеют нулевые нарушения. Timeout120s на transfer, shutdown5s, hard deadline
fork45min; внутренний `JCTools.poll()` не обязан реагировать на interrupt, поэтому
есть внешняя граница процесса. Исключения Agrona abort незавершённый claim;
Disruptor публикует каждый claim в finally, после исключения эксперимент падает.

Preflight проверяет точное заполнение/FULL/drain и по100000 сообщений для1P/4P
каждого транспорта с wrap-around, отдельно Agrona batch32. JUnit дополнительно
проверяет validator на отрицательных примерах, timeout/shutdown и состав плана.

Публикация и ownership: `Thread.start` безопасно публикует transport; latch gate
создаёт happens-before начала workers; успешный offer/commit/publish передаёт
payload через соответствующий publication protocol транспорта. Consumer читает
borrowed binary/preallocated payload только в poll/handler, Quote immutable.
Повторное использование slot разрешает consumer boundary соответствующего
транспорта. Worker поля читаются после done/join, validator принадлежит consumer.
Stress/preflight — свидетельство correctness, а не формальное доказательство JMM.
Успешная попытка bounded; retries под contention не имеют гарантии latency или
справедливости. Validator O(1) на сообщение, O(P) памяти; post-validation O(P).

В каждом run:

- `raw/environment.txt`: JDK, OS, CPU, heap/GC, commit, dirty tree, seed и порядок.
- `raw/<fork-id>/`: command, JVM environment, log, CSV, marker15trials.
- `raw/trials.csv`, `allocations.csv`, `gc.csv`: только основной эксперимент,
  включая warmup. В allocations CSV по одной строке на worker с bytes/CPU/FULL.
- `raw/agrona-batching.csv`, `batching-allocations.csv`, `batching-gc.csv`:
  отдельный batching experiment.
- `raw/sources/`: точные harness/Custom исходники, build files, SHA256SUMS;
  `raw/classpath-SHA256SUMS.txt`: checksums runtime jars.
- `results.txt`, `analysis.md`: автоматически читают сохранённые CSV, исключают
  warmup, дают медианы20trials, min/max и медианы каждого fork.
- `COMPLETE`: весь запуск выполнен; `FAILED.txt` и отсутствие COMPLETE — failure,
  даже если часть fork CSV существует. Partial runs не выдаются за полный опыт.

Источники API — pinned library sources в Gradle cache, в частности
`BatchEventProcessorBuilder.setMaxBatchSize` Disruptor4.0.0. Основные контракты:
[Custom MPSC](../mpsc-ring-buffer/README.md), [Agrona](../agrona/README.md),
[JCTools](../jctools/README.md), [Disruptor](../disruptor/README.md).

Локальный отчёт: [run-001/results.txt](run-001/results.txt),
[анализ](run-001/analysis.md). С LLT-007/009 напрямую не сравнивать:
workload и instrumentation различаются. Latency percentiles здесь не измеряются.

Run-001 завершён:32основные +4batching JVM,480+60trials,5.4млрд сообщений;
278JUnit tests без ошибок. Независимая проверка CSV и source checksums:
[validation.json](run-001/raw/verification/validation.json).
Лучший основной median — JCTools8P25.318M/s; Agrona batch1→32:
13.969→16.776M/s. У Disruptor median0B/msg, но один consumer delta776bytes;
zero-allocation для всего run не заявляется. Финальный анализ вручную дополнен
проверкой raw и исходников Disruptor поверх автоматически сформированной сводки.

Отдельный согласованный [Disruptor batch control](disruptor-control-README.md):
4P/1C,maxBatchSize1/32/1024,6JVM/90trials. Median1.471/18.088/18.330M/s;
это сильное свидетельство влияния batch limit. Старый run-001 сохранён.
