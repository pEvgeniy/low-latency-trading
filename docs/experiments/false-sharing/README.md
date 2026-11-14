# FalseSharingBenchmark

Отдельное учебное упражнение по прямому запросу: два потока независимо увеличивают
два volatile long в одном объекте. OrderBook и production-код не менялись.

## Сценарии

- `adjacent`: один поток вызывает adjacentA и обновляет только counterA, другой —
  adjacentB/counterB. Два поля объявлены рядом в AdjacentCounters.
- `padded`: аналогичные два writer, но между полями отдельный слой inheritance с
  16long padding fields (128B). Оба счётчика находятся в одном PaddedCounters instance,
  включая унаследованные поля. Не используется Unsafe/@Contended/JVM tuning flags.
- Обе state classes имеют `@State(Scope.Group)` и собственный final payload.
  State-wrapper отделяет автоматически добавляемый JMH padding от layout счётчиков.
- `@Threads(2)` и `@GroupThreads(1)` каждого метода дают одну группу с двумя workers.
  Группы adjacent/padded измеряются раздельно. Независимые JMH group instances имеют
  разные state/payload; static mutable state отсутствует.

Один op — одно volatile увеличение. JMH повторяет методы в своих измерительных loops;
ручного внутреннего цикла нет. Возвращаемый long потребляется JMH Blackhole.
В measured methods нет allocations, locks, коллекций и обращения к чужому счётчику.

`++` — read/modify/write, **не атомарный increment**. Здесь это корректно, поскольку
каждый счётчик имеет ровно одного writer. Volatile write happens-before последующего
volatile read того же поля; он не превращает два независимых счётчика в одну общую
переменную для вычислений. Lifecycle/state publication и iteration barriers обеспечивает
JMH. Физический cache-line sharing всё равно возможен.

## Проверка layout и запуска

На OpenJDK21+35-2513 JOL0.17 показал:

| Payload | counterA offset | counterB offset | Расстояние | Shallow size |
|---|---:|---:|---:|---:|
| AdjacentCounters | 16 | 24 | 8B | 32B |
| PaddedCounters | 16 | 152 | 136B | 160B |

Raw output — layout-java21.txt; отдельно запускаемый CheckLayout.java проверяет
adjacent distance8 и padded distance>=128. JOL не входит в benchmark classpath;
его warning о недоступном Instrumentation сохранён, как в предыдущем упражнении.
Padding работает в проверенной JVM; декларации сами по себе такой гарантии не дают.
После смены JVM/layout flags проверку надо повторить.

Расстояние136B исключает общую линию размера64/128B внутри padded payload независимо
от положения начала объекта. У adjacent поля соседние, но абсолютный адрес объекта
не фиксируется: пара может оказаться на границе двух cache lines. Одних относительных
offsets недостаточно для гарантии общей линии в каждом fork.

Компиляция jmhClasses успешна. Smoke-check: один fork, одна warmup и одна measurement
iteration по100ms, два потока. Оба group harness завершились и напечатали:

```text
# Threads: 2 threads (1 group; 1x "adjacentA", 1x "adjacentB" in each group)
# Threads: 2 threads (1 group; 1x "paddedA", 1x "paddedB" in each group)
```

Это проверка запуска, не performance-результат. Полный stdout smoke-check находится
в игнорируемой .gradle/false-sharing-check/smoke.txt; численные scores не публикуются
как доказательство ускорения. Позднее по прямому запросу выполнен отдельный полный
run: [результаты](../../benchmarks/false-sharing/analysis.md).

## Полный запуск

```powershell
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.FalseSharingBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/NEW-false-sharing' --console=plain
```

Throughput, ops/s: **больше — лучше**. 3forks,5×1s warmup,5×1s measurement, два потока;
существующая задача добавляет GC profiler и сохраняет JSON/stdout. Сравнивать aggregate
group throughput adjacent с padded; subresults A/B показывают вклад каждого worker.
Один aggregate op по-прежнему один increment, не пара A+B.

Гипотеза: размещение независимых volatile writers на общей cache line снижает
throughput из-за coherence traffic; padding может уменьшить этот эффект.
Ускорение до полного замера не утверждается. Следует смотреть все forks и CI.
Если воспроизводимого выигрыша нет, нельзя считать гипотезу подтверждённой этим run.

Affinity не задаётся: ОС может распределить workers на разные физические cores,
SMT siblings, P/E cores или мигрировать их. Это влияет на эффект. Увеличение размера
объекта — тоже часть trade-off; результат не обещает ускорения production OrderBook.
Нет CPU/hardware-counter profiling и дополнительных concurrency алгоритмов.

## Первоисточники

- [JMH1.37 FalseSharing sample](https://github.com/openjdk/jmh/blob/1.37/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_22_FalseSharing.java): State padding и проверка field-layout предположений.
- [JMH1.37 Asymmetric sample](https://github.com/openjdk/jmh/blob/1.37/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_15_Asymmetric.java): группы workers.
- [JLS21 §17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): happens-before.
