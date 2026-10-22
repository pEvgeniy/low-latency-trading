# LLT-005.3 — SPSC Latency

22 октября 2026. Codex реализовал упражнение по прямому запросу пользователя.
Это не самостоятельная работа учащегося. Результат — latency **инструментированной**
версии нашей очереди; не latency исходного двухполейного throughput baseline.

## Реализация и измеряемая граница

SpscLatencyBenchmark находится в trading-orderbook/src/spscLatency/java/org/hft/experiments/spsc/.
prepareLatencySpsc генерирует тот же SpscRingBuffer API/FQN из текущего cached+Contended
варианта, добавляя третий long в каждой ячейке, offer(bid,ask,timestampNanos) и
Message.timestampNanos(). Старый offer(bid,ask) делегирует с timestamp=0.
Payload long[] имеет capacity*3 элементов; offset=cell*3. Capacity1024, FIFO, caches,
release/acquire и две @Contended owner groups сохраняются. Timestamp записывается
до release producer cursor и копируется до release consumer cursor вместе с bid/ask.

Instrumented source/class отделены от production и двухполейного варианта. Generated source:
trading-orderbook/build/generated/sources/latencySpsc/org/hft/concurrent/SpscRingBuffer.java.
Снимки queue/benchmark сохранены в raw/sources/. Payload array теперь24576B вместо16384B
без header; дополнительный payload, clocks и validation могут менять производительность.
Эксперимент использует HotSpot internal @Contended только с локальными compiler/runtime flags.

Для workload sequence=8,16,24,... Producer один раз читает System.nanoTime()
**перед первой попыткой offer**. Если FULL, retry использует тот же timestamp;
его значение не обновляется до успешной публикации. Поэтому интервал включает
ожидание Producer из-за FULL, пребывание в очереди, acquire/copy Consumer и вызовы таймера.
Он не является изолированной стоимостью offer/poll или только queue residence time.

Consumer вызывает nanoTime сразу после успешного poll для того же sampled sequence,
до validation и записи sample. Target уже содержит consumer-owned копию всех трёх long:
Producer может переиспользовать ячейку без изменения копии. Разность received−timestamp
пишется в заранее выделенный long[]. Отрицательные разности — ошибка, нулевые допустимы.
Timestamp самого nanoTime может быть отрицательным или нулевым: sampling определяется
sequence, а не sentinel timestamp. Несэмплируемые сообщения несут timestamp=0.

На10 млн сообщений ровно1250000 samples. Для них Producer/Consumer вызывают latency
clock по1250000 раз каждый. В low режиме есть дополнительные **pacing** clock calls
на границе пакетов/во время ожидания, но не запись timestamp на каждое сообщение.
Один long[1250000] (10 млн bytes payload) выделен до всех серий JVM и переиспользуется;
Consumer единолично заполняет его. После успешного join выполняется Arrays.sort и
вычисление percentiles. Сортировка, formatting, logging, native affinity и file I/O вне hot path.

Каждая серия создаёт два долгоживущих platform threads, queue и один target **до** старта
измерения. Они не создаются на каждое сообщение. Одно setup-сообщение предварительно
передаётся и удаляется для linkage VarHandle; оно не входит в workload/samples.
Shared state не содержит per-message latch/barrier: только SPSC flags/caches.
Offer/poll O(1), transfer O(N+retries), sample storage O(N/8), sorting после join O(S log S).

## Прогрев, нагрузки и CPU placement

Запущено6 отдельных JVM: три размещения × две нагрузки. В каждой: одна correctness
серия,5 warmup и10 measurement серий, **каждая по10 млн**. В warmup тоже работают
sampling, load pacing и проверки, чтобы прогревать тот же путь. Итого96 workload серий,
960 млн сообщений,120 млн собранных samples;60 measurement серий и75 млн measurement samples.
Каждая комбинация имеет один JVM fork:10 measurements внутри неё не являются10
независимыми JVM. Уверенность в tail-сравнении ограничена этим дизайном.

Во всех конфигурациях одинаковы instrumented class, capacity1024, stride3,
sampling1/8, @Contended enabled, counters и validation. Смена load управляет только
подачей сообщений. Runtime flags export/RestrictContended/preview/native access одинаковы;
affinity properties различаются по размещению. Queue/benchmark bytecode SHA-256,
JVM args и git HEAD сохранены в raw/manifest.json и environments.

| Конфигурация | Producer logical CPU | Consumer logical CPU |
|---|---:|---:|
| Разные physical cores | 0 | 2 |
| SMT-соседи одного physical core | 0 | 1 |
| Без affinity | OS scheduler | OS scheduler |

Связи подтверждены Windows GetLogicalProcessorInformationEx: i5-13600KF,
14 physical cores/20 logical processors,1 package. Перед каждой pinned серией helper
проверяет SetThreadAffinityMask и фактический GetCurrentProcessorNumber обоих actors;
requested=observed сохранено в worker.log. Native calls выполняются только до start latch.
Helper — прежний отдельный Windows/x64 Java21 FFM-preview experiment, без новой dependency.
Compiler/GC/service threads и посторонние процессы не закреплены и не исключены с CPU.

**High:** Producer отправляет максимально быстро, повторяет offer при FULL.
**Low:** пакеты по8 сообщений, между началами пакетов не менее800ns, то есть
номинальный верхний предел10 млн messages/s до учёта overhead. Ожидание — onSpinWait,
deadline проверяется nanoTime на границе пакета. Следующий deadline отсчитывается от
фактического времени нового пакета; после задержки нет catch-up burst.
Последнее сообщение каждого пакета семплируется. Это фиксированный burst/pacing pattern,
sampling может быть связан с фазой нагрузки; он не случайная выборка всех сообщений.

High/low порядок менялся между размещениями (high→low,low→high,high→low), однако
конфигурации исполнялись последовательно, без рандомизации и повторных JVM forks.
Фактический rate оценивается из duration, а не объявляется равным номинальному.
FULL retries и EMPTY polls считаются локальными long; это число попыток, не доля
времени/точное occupancy distribution. Публичный size() не добавлялся.

## Percentiles и результаты

Nearest rank без интерполяции: для доли p выбирается ceil(p*S)-й элемент
отсортированного массива (индекс ceil(p*S)−1). Вычисление ранга целочисленное с long,
чтобы избежать overflow на9999×1250000 и floating-point погрешности ранга.
Значения p50,p90,p99,p99.9,p99.99,max выводятся в ns **для каждого прогона**.
Ns — единица, не обещание1ns resolution: в этом запуске наблюдения преимущественно
кратны100ns. Стоимость clocks не вычитается, результаты не корректируются.

В summary ниже — **медианы10 per-run percentiles**, а max — худший максимум среди
10 прогонов. Это не percentile объединённой выборки75 млн samples и не среднее latency.
Min/max каждого per-run percentile, p90,p99.99, duration и retry counters — raw/summary.csv;
все60 отдельных измерений — raw/measurements.csv, warmup/correctness тоже сохранены.
Массив raw samples остаётся в JVM до сортировки/перезаписи;600MB бинарных samples
на диск не сохраняются. Вместо них сохранены per-run percentiles и empirical quantile sketches.

| Размещение | Load | p50, ns | p99, ns | p99.9, ns | Худший max, ns |
|---|---|---:|---:|---:|---:|
| Разные physical cores | high | 3350 | 15150 | 105350 | 1128100 |
| Разные physical cores | low | 100 | 60450 | 198100 | 11361700 |
| SMT-соседи | high | 3250 | 5950 | 11200 | 1950400 |
| SMT-соседи | low | 100 | 400 | 180450 | 11497000 |
| Без affinity | high | 10850 | 16300 | 45900 | 170900 |
| Без affinity | low | 100 | 6750 | 64950 | 854300 |

![Профили percentiles по10 прогонам](latency-quantiles.png)

Линии — медианы per-run quantiles, включая median per-run max в последней точке;
полосы — min/max этих per-run quantiles. Поэтому последняя линия не равна столбцу
«худший max» таблицы. Шкала symlog с линейной областью до100ns. PNG/SVG и plot source сохранены.

Один реальный прогон разных cores/high (raw/different_cores-high/run-1.txt):

```text
LLT-005.3 — SPSC Latency

Messages: 10000000
Samples: 1250000

p50:    600 ns
p90:    11800 ns
p99:    15700 ns
p99.9:  113900 ns
p99.99: 1102700 ns
max:    1109600 ns
```

Нагрузка подтверждена поведением counters. Медианы EMPTY polls на10 млн сообщений:
different cores high273201 vs low24896558.5; SMT high52905 vs low26185175.5;
unpinned high81961.5 vs low24919983. FULL retries также наблюдались в high и иногда low.
Медианная duration high:97.6/58.4/115.3ms; low:1092.1/1057.4/1021.4ms соответственно.
Таким образом low фактически около9–10 млн messages/s и существенно чаще видит EMPTY,
а high имеет заметно более высокую подачу. Half-integer counters — медианы двух центральных
целочисленных наблюдений, не дробные попытки.

При low типичный sample p50 ниже, но хвосты не монотонны: на закреплённых actors
есть maxima около11ms. Удалять их или объявлять низкую нагрузку гарантией лучшего p99
нельзя. Возможны scheduling/JIT/GC/interrupt влияния и накопление сообщений во время
пауз; конкретная причина не установлена. Без affinity в этом запуске max оказался
меньше некоторых pinned max — это не доказательство превосходства OS placement.

## Correctness, allocations и пределы вывода

Обычный build прошёл. testSpscLatency прошёл120 JUnit tests:115 прежних плюс5 новых
проверок timestamp/FIFO между потоками, FULL/EMPTY/reuse, cursor overflow и nearest-rank
percentiles на1250000 значениях. Timestamp тестируется и отрицательными long:
нулевой timestamp не является признаком отсутствия sampled сообщения.
Во всех96 workload сериях Processed=10000000, Samples=1250000, Invalid=0;
проверяются bid=sequence*10,ask=bid+1, FIFO, timestamp несэмплируемых сообщений,
неотрицательная разность, ровное число samples и EMPTY после join.

Все60 measurement серий показали **Producer/Consumer allocated bytes=0/0** по
приблизительным ThreadMXBean counters, снятым actor до/после transfer loop.
Setup, native/reflection, sorting и output в эти counters не входят. В ранних
correctness/warmup сериях служебные allocations могли наблюдаться; в measurement
они запрещены. Первоначальный smoke8000 messages был отклонён из-за ненулевых counters
во время недостаточного прогрева. В результатах полного workload он не смешан.

Это **не zero-GC всей JVM**. Coordinator снимал GC collection counters перед thread.start
и после join; в measurement windows наблюдалось два increments. Окно включает startup,
поэтому это не точное доказательство GC-паузы внутри конкретного sample. Allocations
послепрогонной сортировки/отчётов могут влиять на дальнейшую JVM; выбросы оставлены.
Размер/таймеры/счётчики/проверки сами меняют performance относительно прежнего throughput.
JIT steady state и clocks/cross-core timer overhead отдельно не исследовались.

Producer здесь **closed loop**: FULL замедляет производство будущих сообщений.
Sample включает retry текущего сообщения, но не задержку сообщений, которые внешний
fixed-rate источник уже создал бы во время остановки. Поэтому backpressure не устраняет
Coordinated Omission; коррекция и open-loop источник намеренно не добавлены, это отдельная тема.
Результаты относятся к1/8 systematic samples, не гарантируют покрытие всех выбросов
несэмплируемых сообщений и не являются trading E2E latency.

## Воспроизведение

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat build :trading-orderbook:testSpscLatency `
  :trading-orderbook:compileSpscAffinity --console=plain
python docs/experiments/spsc-latency/run_latency.py `
  --jdk C:/Users/progg/.jdks/openjdk-21 `
  --output trading-orderbook/build/reports/spsc-latency-NEW
```

Контроллер требует новый пустой output directory, запускает6 JVM с одинаковыми flags
и внешним timeout180s на конфигурацию. Внутри каждой передачи общий deadline60s,
startup deadline10s; threads daemon, cleanup joins bounded. Timeout/invalid payload/
неверное число samples/ненулевые или недоступные allocation counters measurement — ошибка,
успешный completed.txt/summary не создаётся. Частичные raw-файлы могут остаться для диагностики.

Одна high/no-affinity JVM без Python/native helper:

```powershell
.\gradlew.bat :trading-orderbook:spscLatencyBenchmark --console=plain `
  -PlatencyOutputDir=trading-orderbook/build/reports/spsc-latency-single-NEW
```

Параметры: latencyMessages=10000000 (положительное кратное8), latencyWarmups>=5,
latencyMeasurements>=10, latencyLoad=high|low, latencyBatchGapNanos=800,
latencyOutputDir. Python имеет аналогичные --messages/--warmups/--measurements/
--batch-gap-nanos/--timeout/--output. Все измерения в этом отчёте используют defaults.
Java toolchain21; Oracle OpenJDK21+35-2513, Windows11/amd64, i5-13600KF, Gradle9.6.0.
Build/tests не запускаются параллельно с нагрузкой. Normal build не запускает benchmark.

Первичные источники:

- [Java21 System.nanoTime: elapsed time, origin и resolution](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()).
- [Java21 VarHandle: release/acquire publication](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [Windows CPU placement и helper](../spsc-ring-buffer/validation/README.md).
