# LLT-007.2 — MPSC Contention

Реализовано и запущено Codex по прямому запросу пользователя 24 октября 2026 года.
LLT-007.1 принят пользователем как baseline. Код основной очереди не изменялся.
Задание относится к сохранённому Roadmap v1.0; LLT-008 автоматически не начинается.

## Гипотеза и эксперимент

Гипотеза: увеличение числа producers повышает конкуренцию за producerSequence,
поэтому throughput bounded MPSC может снижаться при росте failed CAS/message.
Это гипотеза о наблюдаемой зависимости, а не заранее доказанная CPU-причина регрессии.

Ожидаемые наблюдения: при1P strong CAS failures равны0; при2/4/8P появляются failed CAS.
Медианный throughput может вырасти, выйти на плато или снизиться: единственный consumer,
publication holes, cache traffic и OS scheduling также влияют на результат.
Гипотеза о снижении throughput не подтверждается, если измерения показывают его рост
или различия тонут в разбросе. Эти counters не отделяют CAS cost от false sharing и consumer cost.
Оптимизации, padding, affinity и hardware counters в этом упражнении не добавлялись.

## Workload и границы измерения

- Capacity1024, один consumer,1/2/4/8producers. По10 000 000 сообщений **суммарно за trial**.
  Каждому producer достаётся10 000 000 / P последовательных сообщений.
- Отдельная JVM на каждую конфигурацию. В каждой: correctness preflight на100тыс.,
  затем ровно5 warmup и10 measurement trials полного размера. Порядок JVM с seed20261024:
  1P→2P→8P→4P; JVM выполняются последовательно.
- Каждый trial создаёт свежее кольцо и platform threads. Аллокации setup и запуск потоков
  вне интервала. JVM/JIT прогреваются между trials, но workers не переиспользуются.
- Все workers доходят до ready gate; coordinator отпускает общий start gate.
  Elapsed = последний worker finish timestamp минус первый worker start timestamp,
  снятые непосредственно вокруг transfer loops после start gate. Join и post-validation
  вне timing. Задержка запуска отстающего worker относительно первого входит в интервал.
- Throughput =10 000 000 / elapsedSeconds, в M msg/s. Это validated component throughput,
  включающий online checks consumer и instrumentation, без оценки latency/percentiles.
  Приводится медиана10 throughput values, а также min/max; это не confidence interval.
- Closed-loop producers: при FULL повторяют тот же payload через Thread.onSpinWait().
  Consumer при EMPTY/PENDING также использует Thread.onSpinWait(). Нет throttling/affinity.

## Локальные counters без shared update на каждое сообщение

`prepareCountedMpsc` генерирует экспериментальный MpscRingBuffer из текущего production
source. Генерация проверяет уникальность каждого заменяемого fragment и падает при
несовпадении anchors. Source set `mpscContention` изолирован от main/JMH.

В сгенерированном `offerCounted` failed CAS накапливаются в локальном long внутри вызова.
Возвращаемый primitive long кодирует результат:

- result>=0: сообщение опубликовано, result — число failed CAS;
- result<0: FULL, число failed CAS до этого возврата равно -result-1.

Таким образом, failures перед последующим FULL тоже учитываются. Production API boolean
сохраняется в варианте через wrapper для запуска тех же deterministic/model tests.
В measured producer loop вызывается offerCounted напрямую; afterClaim всегда null.
Payload, массивы, поля, CAS и release/acquire протокол остаются как у baseline.
Дополнительные счётчики не добавляются в layout очереди или соседние shared hot fields.

Producer держит long localCas/localFull; consumer держит localPending/localEmpty.
После своего timed loop worker единожды записывает результат в общие массивы.
Coordinator суммирует их после join. Нет AtomicLong/LongAdder/ThreadLocal для stats.
Failed CAS, FULL и PENDING — **число событий, не длительность ожидания**.
Показатели зависят от retry/idle policy и instrumentation; это не аппаратные cache counters.

## Correctness и allocations

Bid кодирует producerId в старших32bits и local sequence в младших32bits; ask=bid+1.
Consumer проверяет диапазоны, payload invariant, bitmap отсутствия duplicates и точный
ожидаемый sequence каждого producer. После join проверяются полнота bitmap, конечные
счётчики всех producers и final EMPTY. Любая ошибка/timeout запрещает успешный summary.
Значения lost/duplicates/orderingViolations=0 появляются только после успешной проверки.
Timeout не считается измерением с нулевыми потерями. Ошибки workers передаются coordinator;
периодические cancellation checks и interrupt cleanup ограничивают зависания.

ThreadMXBean включён до trials. Каждый worker прогревает вызов counter до start gate,
снимает allocated bytes до и после transfer loop. Setup, gate, запись результатов,
CSV/logging и post-validation не входят в allocation region. Online checks включены.
Если extension недоступен или любой measured worker выделил ненулевое число bytes,
suite завершается ошибкой. Warmup deltas сохраняются отдельно, не отбрасываются из CSV.
Counters приблизительные по контракту JDK; нулевой delta не доказывает отсутствие GC
или allocations в coordinator/JVM. Естественный GC setup-объектов может влиять на timing.

## Воспроизведение

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:mpscContention `
  '-PmpscContentionOutputDir=docs/experiments/mpsc-contention/NEW-run' --console=plain
```

Output directory обязан быть новым. Benchmark не входит в build/check и запускается
после завершения correctness tests, без одновременных тестов/benchmarks/profiling.
Быстрая проверка runner и16 baseline deterministic/model executions на counted variant:
`./gradlew.bat :trading-orderbook:testMpscContention` (входит в check).

Окружение: Intel Core i5-13600KF,20 logical processors, Windows11 amd64,
OpenJDK21+35-2513 (Oracle Corporation), G1, без JVM args/affinity.
Гетерогенные P/E cores и SMT не контролировались. Heap max по runtime:8 552 185 856 bytes.
Base commit7eae71bb9c967c25bbaae7bb0c1e9e4560ee60e9, dirty working tree;
точные sources и SHA-256 сохранены в [raw/sources](raw/sources/SHA256SUMS.txt).

## Результаты

Полные per-trial CSV (warmup/measurement), allocation deltas каждого worker, logs,
environment и порядок запуска сохранены в `raw/`. Итоговый файл создаётся только
после успешного завершения всех четырёх JVM: [results.txt](raw/results.txt).

| Producers | Median M msg/s | Min–max M msg/s | Failed CAS | FULL retries | PENDING observations |
|---:|---:|---:|---:|---:|---:|
| 1 | 11.990 | 9.800–14.823 | 0 | 6 629 044 | 8 229 899 |
| 2 | 9.541 | 7.192–11.411 | 49 552 007 | 18 293 532 | 8 984 881 |
| 4 | 6.984 | 5.530–13.912 | 116 966 134 | 150 640 353 | 17 956 046 |
| 8 | 2.899 | 2.423–5.017 | 314 721 060 | 3 304 728 940 | 109 804 162 |

Throughput — медиана10 measurements; counters — **сумма по10 measurements**, то есть
на100млн доставленных сообщений в каждой строке. Warmup исключён из этих агрегатов.
Дополнительный EMPTY total:2 899 885 /719 060 /4 248 894 /5 575 791 для1/2/4/8P.
Failed CAS/message:0 /0.496 /1.170 /3.147; FULL/message:0.066 /0.183 /1.506 /33.047.

Во всех60 полных trials, включая warmup: lost=0, duplicates=0, ordering violations=0.
Во всех40 measured trials allocated bytes каждого producer и consumer равны0.
`clean build` успешен:207 JUnit executions, включая16 baseline tests на counted variant
и7 runner/API tests; benchmark запущен отдельно после tests.

**Наблюдение:** медианный throughput в этой серии снижается с ростом producers;
одновременно растут failed CAS/message и FULL/message. С1P нет конкурирующих writers
reservation cursor и CAS failures равны0. PENDING при1P допустим: consumer может увидеть
reservation между CAS и publication единственного producer; это не ошибка алгоритма.

**Интерпретация:** результаты согласуются с гипотезой contention, но не выделяют его
причинный вклад.8P делает в среднем3.147 неудачных CAS на доставленное сообщение,
однако большой FULL count может отражать consumer bottleneck, head-of-line blocking
и/или scheduling. По этим данным нельзя объявить false sharing измеренной причиной.
У4P особенно велик разброс: отдельные trials13.741–13.912 M msg/s соседствуют с5.530–7.437.
Поэтому монотонность медиан не означает, что каждый4P trial медленнее каждого2P trial.

## Ограничения выводов

Один fork на конфигурацию и10 trials внутри него не показывают межпроцессный разброс.
Фиксированные5 warmups не доказывают steady state JIT/частот CPU.
Consumer выполняет bitmap/sequence checks, поэтому его скорость может ограничивать очередь.
Нагрузка использует инструментированный вариант; increment и возврат CAS stats сами имеют
стоимость, а instrumentation также может менять JIT decisions и interleavings.
Нельзя выдавать эти числа за throughput неизменённого production offer или сравнивать
их напрямую с прежним SPSC workload. Failed CAS коррелирует с contention, но причинный
вклад CAS/cache lines/consumer/OS этим экспериментом не разделён.
Stress tests и успешный replay не являются формальным доказательством concurrent correctness.

## Первоисточники

- [Java21 VarHandle: strong CAS, acquire/release](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [Java21 ThreadMXBean: allocation counters](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
