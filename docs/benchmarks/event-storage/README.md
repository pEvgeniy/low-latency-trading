# Heap vs Off-Heap Event Storage — 3 ноября 2026

Реализация и измерения сделаны Codex по прямому запросу; это отдельная практическая
лабораторная Stage 3 из задания, а не завершение roadmap LLT-003 (SPSC).
Domain OrderBook не меняется. Код находится в `memory-layout-lab/src/main/java/org/hft/experiments/eventstore`,
JMH — в соответствующем `src/jmh`, tests — в `src/test`.

## Контракт

Фиксированная capacity >= 0, исходные поля равны нулю. Это raw storage:
принимаются любые long/byte, без инвариантов доменного Order. Индексы строго
0 <= index < capacity; неверный индекс даёт IndexOutOfBoundsException до мутации.
Отрицательная capacity — IllegalArgumentException. Packed capacity * 32 проверяется
Math.multiplyExact до allocation: overflow — ArithmeticException. Максимальная
представимая packed capacity — 67 108 863; это предел формата int-indexed ByteBuffer,
а не гарантия доступной памяти. OOME при нехватке ресурсов остаётся возможным у всех вариантов.
Валидные put/get — O(1), constructor и память — O(N). Один поток владеет store;
thread-safety/atomic multi-field publication отсутствуют. Mutable internal objects и buffers наружу не выдаются.

ObjectEventStore содержит MarketEvent[] с заранее созданными mutable objects:
put меняет поля, не создаёт новый event. PrimitiveEventStore — три long[] и byte[].
HeapPackedEventStore и DirectEventStore используют общий код absolute accesses,
fixed LITTLE_ENDIAN, offsets 0/8/16 для ID/price/quantity, 24 для type, 25..31 padding.
position/limit не меняются; buffer остаётся приватным. Direct storage живёт столько,
сколько достижим его owner; освобождение через JVM cleaner не детерминировано.
Ручной free и internal Unsafe не используются.

## Гипотеза и эксперимент

Ожидаем, что SoA уменьшит объём активно читаемых данных в price-only scan,
а random access сильнее пострадает с ростом working set. Packed heap/direct
контролируют одинаковый layout; direct не получает заранее предпочтения.
Критерий отказа от переноса на direct: нет устойчивого выигрыша выбранного workload,
а native memory/lifecycle усложняются. Никакой production миграции эта работа не делает.

JMH 1.37, один thread, 2 sequential JVM forks на каждую из 48 конфигураций,
3 x 500 ms warmup + 5 x 500 ms measurement, throughput + GC profiler.
В каждом fork только одна реализация, что позволяет JIT специализировать interface calls.
Создание store, объектов, инициализация событий, Random и Fisher–Yates — Trial setup.
Seed 20261103, ID=i+1, price=10000+i, quantity=100+i, type=i%5.

- Sequential scan: sum priceTicks всех N записей.
- Random access: sum priceTicks по фиксированной случайной перестановке всех N индексов;
  чтение int[N] indices входит во время. Это sampling без повторов, не iid draws.
- Update: последовательный read-modify-write через общий put: price+1, quantity XOR 1,
  прежние ID/type. Время включает reads и повторную запись ID/type; это не изолированный setter.
- Full event scan: sum всех четырёх полей всех N записей.

Один JMH op — полный проход. Возвращаемые primitive checksums потребляет JMH.
Setup сверяет scan sums; после каждой iteration вне timing все поля проверяются
по независимому арифметическому oracle с числом update passes. Эта проверка также
читает working set между iterations. Update state сохраняется между invocations.

`events/s = scans/s * N`; `B/event = gc.alloc.rate.norm / N`.
Это amortized batch throughput, не latency отдельного getter, книги или feed pipeline.
Ошибки ± в таблице — JMH scoreError (99.9% confidence interval), масштабированный как score.
Два forks и короткие iterations ограничивают уверенность; близкие значения не ранжируем строго.
CPU affinity, frequency, фоновые процессы и cache/TLB counters не контролировались.
Timing сам по себе не доказывает vectorization, cache misses или причину JIT-различий.

## Воспроизведение

Из корня репозитория, PowerShell, JAVA_HOME указывает на JDK 21:

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
./gradlew.bat clean build :memory-layout-lab:jmhClasses --console=plain
New-Item -ItemType Directory -Force docs/benchmarks/event-storage/run-002 | Out-Null
./gradlew.bat :memory-layout-lab:eventStoreDiagnostics --console=plain *> docs/benchmarks/event-storage/run-002/diagnostics.txt
./gradlew.bat :memory-layout-lab:eventStoreJmh -PeventStoreOutputDir=docs/benchmarks/event-storage/run-002 --console=plain
python docs/benchmarks/event-storage/summarize.py docs/benchmarks/event-storage/run-002
```

Не запускать тесты/другие нагрузки одновременно с JMH. Задача отказывается
перезаписывать существующий results.json; для повторения нужен новый output directory.
Diagnostics stdout для повторного run следует сохранить в `diagnostics.txt`, если нужны memory tables.
Benchmark не входит в test/build. JMH dependencies изолированы в source set jmh.
Параметры forks/warmup/measurement закреплены annotations; для более длинного повторения
их можно увеличить, сохранив новые source hashes и результаты отдельно.

Raw run-001: [JMH log](run-001/jmh.txt), [JSON](run-001/results.json),
[diagnostics](run-001/diagnostics.txt), [environment](run-001/environment.json),
[build](run-001/build.txt), [source hashes](run-001/source-sha256.txt).
[Полные таблицы throughput, allocations и памяти](run-001/tables.md).

## Наблюдения run-001

Окружение: Windows 11 build 26200, Intel Core i5-13600KF (20 logical CPUs),
Amazon Corretto 21.0.4+7-LTS, Gradle 9.6.0. Commit до лабораторной:
`fd7ca940a8c0a9190a4771a5b254ef6ee395af85`, рабочее дерево уже содержало изменения;
точные новые исходники идентифицируются SHA-256 manifest. JVM flags — стандартные
encoding/locale из Gradle, без ручного выбора collector, heap size или affinity.

На N=1 048 576 (M events/s, mean ± JMH error):

| Store | Sequential | Random | Update | Full event | Storage MiB, estimate |
|---|---:|---:|---:|---:|---:|
| Object | 375.76 ± 247.45 | 116.61 ± 9.78 | 332.70 ± 170.41 | 383.47 ± 241.41 | 44.00 |
| Primitive SoA | 3938.05 ± 980.38 | 496.22 ± 246.07 | 944.49 ± 730.33 | 1062.29 ± 827.79 | 25.00 |
| Heap packed | 629.84 ± 315.14 | 154.04 ± 13.41 | 434.77 ± 217.29 | 520.52 ± 299.13 | 32.00 |
| Direct | 686.32 ± 334.51 | 153.85 ± 10.18 | 440.43 ± 226.63 | 530.37 ± 300.61 | 32.00 + excluded metadata |

Факты этого запуска:

- SoA имеет самое высокое среднее во всех 12 сочетаниях workload/size; это
  описательное наблюдение, не доказательство устойчивого превосходства каждой пары.
- Sequential SoA меняется с 4566 до 3938 M/s при росте N; object — с 3128 до 376,
  heap packed — с 4363 до 630, direct — с 4370 до 686. Dataset size сильно влияет
  на относительные результаты; один малый набор недостаточен для выбора layout.
- Random access деградирует у всех: на большом наборе SoA 496 M/s,
  object 117, оба packed около 154. В price-only SoA читает только long[] цен,
  а random workload дополнительно читает indices. Это согласуется с гипотезой
  locality/меньшего активного footprint, но без counters причинная доля не установлена.
- Heap/direct packed на большом наборе имеют перекрывающиеся intervals во всех
  четырёх workload. Выбирать direct ради CPU throughput по этим данным оснований нет.
- Для SoA full scan/update требуют всех массивов, преимущество price-only scan
  сокращается. JIT может менять bounds-check elimination/inlining/vectorization;
  assembly/profiling не собирались, эти механизмы остаются объяснениями для проверки.
- Warmed ThreadMXBean: 0 B на всех 60 trials. JMH residual allocation составляет
  примерно 0.00000234–0.00011576 B/event; measurement GC count = 0 во всех конфигурациях.
  Это не измерение native allocation и не доказательство zero-GC всего приложения.

Разброс особенно велик в sequential/full/update. Короткие windows, два forks,
планировщик и неконтролируемый фон ограничивают выводы; raw iterations сохранены.
Повторный более длинный прогон с контролем окружения нужен для строгого выбора
близких реализаций, но не выполняется автоматически как новая оптимизационная работа.
Native I/O, стоимость создания/освобождения, долгоживущий GC pressure и tail latency
в задачу этого CPU-only сравнения не входили. Direct может быть полезен по этим
другим причинам; данный эксперимент их не устанавливает.

Проверки: полный `clean build` до JMH PASS; после добавления проверки точного
packed layout дополнительный `:memory-layout-lab:test` PASS (10 executions).
Суммарно в test-results после финальной проверки: 294 executions,
0 failures/errors/skipped; benchmarks проверили все поля после каждой iteration.
[JUnit XML](run-001/event-store-tests.xml), [финальный test log](run-001/final-test.txt).

## Как считаем память и allocations

Оценка памяти через JOL 0.17: shallow size store + массивы + N shallow MarketEvent;
для heap packed — store + HeapByteBuffer + byte[]. Compressed oops 4 B, alignment 8 B.
JOL сообщил невозможность dynamic attach; это оценка по VM layout, не agent heap census/RSS.
Direct: shallow store+DirectByteBuffer и отдельно 32N native bytes. Cleaner/Deallocator,
allocator metadata, page alignment и shared JVM bookkeeping исключены: 88 heap bytes
для direct — нижняя оценка, а не полный retained footprint.
Примерное object storage: 44N+32; primitive:25N+96; heap packed:32N+96.
Для random workload дополнительно активно читается int[N]: около 4N+16 bytes.
Все варианты создают indices в setup, даже если конкретный benchmark его не читает.
Для sequential price-only SoA активно читает около 8N payload bytes; для full/update —25N.
Число затронутых cache lines у object/packed зависит от layout/cache, здесь оно не измерялось.

Отдельный ThreadMXBean diagnostic: каждый trial — 1 млн put+четыре getters,
после 20 тыс. warmup операций, пять trials на каждую пару store/size.
Все 60 allocation deltas = 0 bytes. Это локальное свидетельство валидного hot path;
constructor и exceptional paths выделяют память. GC profiler JMH включает служебный шум JVM/harness;
его положительные B/op сохранены в таблице. Native allocations GC profiler не измеряет.
Allocation/free стоимость создания store и влияние на длительные GC cycles этим workload не проверяются.

## Первоисточники

- [ByteBuffer Java 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html):
  direct allocation/deallocation дороже, native I/O может избегать промежуточного копирования;
  CPU-only доступ не получает гарантированного ускорения.
- [OpenJDK JMH samples](https://github.com/openjdk/jmh/tree/master/jmh-samples/src/main/java/org/openjdk/jmh/samples):
  dead code, loops, forks, state и blackholes.
- [OpenJDK JOL](https://github.com/openjdk/jol): layout и размеры Java объектов.
