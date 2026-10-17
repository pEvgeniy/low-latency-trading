# OrderBook: исследование allocations через JFR

Дата: 2026-10-17. Production-код не изменялся. Исходный commit:
`1fffe78f193e37bc83a0a4110412623f0ec38c51`; benchmark/профилирование поверх него.

## Результат

Baseline **214,400272 B/event** объясняется boxing ключей, immutable snapshots и
узлами двух ID maps. Новых `TreeMap.Entry` в measurement samples не обнаружено.
Это ожидаемо для данного workload: все ценовые уровни существуют заранее и не удаляются.
Отсутствие allocation samples не означает отсутствия CPU-cost поиска в TreeMap.

В отдельной диагностической JVM с тем же Corretto 21 измерены shallow sizes через
`Instrumentation.getObjectSize`: Long — 24 B, Order — 40 B, HashMap.Node — 32 B,
LinkedHashMap.Entry — 40 B. Это размеры отдельных объектов, без referenced objects.
Диагностический agent **не подключался к benchmark**.

Подсчёт путей в текущем коде для одного цикла из пяти событий:

| Объект | Объектов/цикл | Размер | B/event по модели |
|---|---:|---:|---:|
| Long (boxing ID и priceTicks) | 32 | 24 B | 153,6 |
| Order | 4 | 40 B | 32,0 |
| LinkedHashMap.Entry | 2 | 40 B | 16,0 |
| HashMap.Node | 2 | 32 B | 12,8 |
| Всего | 40 | — | **214,4** |

32 boxing sites за цикл: ADD — 6, EXECUTE — 4, CANCEL_PARTIAL — 4,
REPLACE — 14 (включая внутренние remove/add), DELETE — 4. Входные long здесь
вне стандартного Long cache. Создание Long происходит и при `get`/`containsKey`/
`remove`, когда primitive long передаётся в Map<Long, ...>, а не только при `put`.
Четыре Order создаются при ADD, двух частичных уменьшениях и REPLACE.
Узлы обеих maps создаются при ADD и при добавлении replacement.

Это модель потенциальных allocations по исполняемому пути, не точная трасса каждого
объекта: JIT может устранять временные объекты. Её совпадение с независимым GC baseline
до десятых байта и наличие этих четырёх типов в JFR — сильное подтверждение объяснения.
Нельзя объявлять число B/event универсальным для других JVM, flags и workloads.

## Что и как записано

- Corretto 21.0.4+7, JMH 1.37, Gradle 9.6.0, Windows 11, i5-13600KF.
- 10 000 исходных заявок, 50 уровней/сторону, 1 000 событий/batch, seed 20261017.
- 20% каждого из ADD / EXECUTE / CANCEL_PARTIAL / REPLACE / DELETE.
- 3 forks, 5×1 s warmup, 5×1 s measurement, 1 thread, Throughput, `-prof gc` + `-prof jfr`.
- JFR запускается перед первой measurement iteration и останавливается после последней.
  Trial setup и warmup не входят в записанный временной интервал; iteration control входит.
- `allocations.jfc` построен из JDK `profile.jfc`; ObjectAllocationSample включён
  со stack traces и throttle 1000/s. TLAB allocation events не включались.
- JMH JFR profiler добавляет `-XX:+UnlockDiagnosticVMOptions`,
  `-XX:+DebugNonSafepoints`, `-XX:FlightRecorderOptions=stackdepth=64`.
  Эти external-profiler flags не перечислены в основном поле jvmArgs JSON/VM options header;
  их следует учитывать отдельно, см. environment.json и исходник профайлера.
- Benchmark возвращает книгу; `@OperationsPerInvocation(1000)` нормализует ops и B/op
  на **событие**, а не batch. Random, snapshots, checksum и подготовка вне timed method.
- В каждом fork два preflight replay вернули исходный snapshot/checksum. Три checksum совпали:
  `ece2743988bba9757a7017554c8df21c9fb8f82bb8bc52be706fe3080f06df13`.

JFR-прогон: **15 287 556 ± 6 473 216 events/s**, **214,822440 B/event**.
Большой разброс между forks; overhead/control первого measurement тоже попадают в GC profiler.
Это диагностический прогон, его throughput не заменяет GC-only baseline
25 267 673 ± 531 478 events/s. Разницу нельзя целиком приписать JFR:
частоты, affinity, scheduling и фоновая нагрузка не контролировались.

## Почему сырые проценты JFR вводят в заблуждение

ObjectAllocationSample — **weighted sample**, а не событие на каждый объект и не
точный размер объекта, указанного в sample. Weight отражает приращение счётчика
выделенных байтов потока с предыдущего отправленного sample.

У первого worker sample каждого fork weight равен 20,814 / 20,695 / 25,943 GB,
хотя сами записи длятся около пяти секунд. Это накопления до старта записи,
включая warmup. Их атрибуция одному Long и одному стеку искажает статистику.
Сумма всех raw weights — 117,032 GB; доля Long в ней — 91,57%.

Анализатор сохраняет raw tables и отдельно sensitivity analysis: исключает
**первый по timestamp** sample каждого потока каждого fork. Порядок чтения RecordingFile
не гарантирует хронологический порядок между thread buffers, поэтому перед анализом
события сортируются. Исключённые samples сохранены в `first-samples.tsv`.
Оставшийся вес — 49,513 GB. Эта коррекция теряет и небольшую часть полезного интервала,
поэтому также не является точным accounting.

| Тип | Samples после исключения границы | Доля weighted bytes |
|---|---:|---:|
| java.lang.Long | 11 370 | 80,22% |
| org.hft.orderbook.Order | 2 197 | 9,97% |
| java.util.LinkedHashMap.Entry | 1 116 | 5,08% |
| java.util.HashMap.Node | 728 | 4,73% |

Проценты JFR заметно отличаются от модели 214,4 B/event: sampling, большие веса
отдельных samples и периодический короткий workload ограничивают точность атрибуции.
Не переводить эти проценты в «точно N байт каждого типа на событие». Общий B/event
берём из GC profiler, JFR используем для обнаружения типов и call stacks.

## Методы и отделение benchmark overhead

Стеки с Long ведут через `Long.valueOf` в:

- `OrderBook.requireLevel` (строка 188) и `requireFreeId` (196): глобальный ID-index;
- `PriceLevel.find` (47), `requireOrder` (106): повторные ID lookups;
- `PriceLevel.add` (64, 68), `reduce` (92), `remove` (100): ключи map;
- `OrderBook.add` (50, 56, 57), `replace` (104), `remove` (70): price и ID keys.

Order: `OrderBook.apply` (37), `OrderBook.replace` (102), `PriceLevel.reduce` (90).
Map nodes: `HashMap.newNode` / `LinkedHashMap.newNode`, вызываемые из
`OrderBook.add` (57) / `PriceLevel.add` (68).
Полные стеки и estimated weights находятся в allocation-sites TSV; ранжирование
отдельных строк кода остаётся sampling-оценкой, а не точным счётчиком объектов.

После исключения первых samples 99,99965% sampled weight имеют production frames
`org.hft.orderbook.*` под `OrderBookBenchmark.applyBatch`; оставшееся — JMH/control
и JDK/JFR. **Это доля samples, не доказательство точного процента overhead.**
Raw overhead weights существенно выше и тоже подвержены carry-in.

Подготовка 10 000 заявок и массива событий в setup отсутствует в measurement stacks.
Основные runtime allocations возникают внутри production apply, а не в генераторе событий.
Наличие generated JMH stub ниже по стеку не делает всю аллокацию «расходами JMH»:
нужно смотреть ближайший allocation site и production caller.
Ненаблюдаемые samples не доказывают нулевой overhead. JFR/GC-profiler имеют также
CPU/native overhead, который нельзя оценить только по Java allocation samples.

## Mission Control

Скачан официальный portable Adoptium JMC 9.1.2 в игнорируемую `.gradle/tools/jmc/`;
URL и SHA-256 архива сохранены в environment.json. Установки в систему не было.
JMC запускался с `-vm <Corretto21>/bin/javaw.exe -data <local workspace> -open <fork.jfr>`.
Проверены существование и Responding окон «JDK Mission Control».
В startup log есть OSGi/Felix resolution error; наличие окна не доказывает успешное
открытие редактора записи. Нативный интерфейс здесь визуально не проверен;
числа и стеки выше получены через `jdk.jfr.consumer`, а не прочитаны с экрана JMC.

Для ручной проверки открыть File → Open File → один из `fork-*.jfr`;
перейти к Memory/allocations и Event Browser → `jdk.ObjectAllocationSample`.
Сравнить классы, Weight и Stack Trace; первые огромные worker samples не интерпретировать
как размер единственного Long. Сравнивать все три fork, а не только последний.
`profile.jfr` — копия последнего fork, повторно в анализ не включена.

## Гипотезы для будущих отдельных экспериментов

1. **Снизить boxing ключей.** Primitive-long ID-index/FIFO lookup либо сокращение
   повторных lookup с уже найденным внутренним объектом. Проверить, какие boxing
   остаются после JIT: устранение только price boxing затрагивает небольшую часть.
   Ожидание: меньше Long samples и B/event; 153,6 B/event — верхняя оценка всей
   категории, не обещание ускорения. ID uniqueness и атомарная валидация обязательны.
2. **Mutable внутреннее состояние, immutable snapshot на чтении.** Сохранить внешний
   контракт Order, но сравнить обновление quantity без нового Order в каждом reduce.
   Ожидание: снижение Order allocations; текущая категория около 32 B/event по модели.
   Полное устранение этой категории одним изменением reduce не ожидается.
   Проверять aliasing, FIFO, lifetime и стоимость snapshot/query отдельно.
3. **Снизить churn map nodes на lifecycle заявки.** Проверить представление с
   собственным внутренним узлом и общим ID-index/FIFO, затем при необходимости reuse.
   Ожидание: снижение HashMap.Node/LinkedHashMap.Entry (28,8 B/event по модели).
   Риски: сложность удаления/REPLACE, retention, stale references и нарушение FIFO.

Production-код сейчас **не менялся**. Для любого будущего варианта: одна гипотеза за раз,
тот же seed/event mix, unit/model tests, совпадение snapshots/checksum, затем GC-only JMH
с теми же параметрами и повторный JFR. Отказаться от варианта при нарушении correctness,
отсутствии воспроизводимого снижения allocations или неприемлемом усложнении/регрессии
производительности. Снижение B/event само по себе не гарантирует throughput/latency gain.

## Воспроизведение и артефакты

Из корня проекта с JAVA_HOME на Corretto21; properties в PowerShell передаются целиком:

```powershell
.\gradlew.bat :trading-orderbook:jmh `
  "-PjmhInclude=org.hft.benchmarks.OrderBookBenchmark.*" `
  "-PjmhOutputDir=docs/benchmarks/NEW-orderbook-jfr" `
  "-PjmhJfrConfig=docs/benchmarks/2026-10-17-orderbook-jfr/allocations.jfc" `
  --console=plain

java docs/benchmarks/2026-10-17-orderbook-jfr/AllocationAnalysis.java `
  docs/benchmarks/2026-10-17-orderbook-jfr
```

JMH 1.37 по умолчанию перезаписывает один `profile.jfr`. JMH-only postprocessor
`PreserveJfrFork` сохраняет `fork-<pid>.jfr` после каждого trial. Для нового запуска
использовать **новую директорию**, иначе анализатор объединит старые и новые forks.

В [папке артефактов](2026-10-17-orderbook-jfr/) сохранены три JFR, JSON/stdout,
конфигурация, environment/hashes, raw/boundary-excluded TSV и исходник анализатора.
Исходники benchmark/Gradle/postprocessor сохранены в `sources/`.
Проверка `gradlew.bat build :trading-orderbook:jmhClasses --console=plain` успешна;
существующая задача test — UP-TO-DATE (нового запуска unit tests не было).
`git diff --check` прошёл; production diff пуст.
`ObjectSizes.java` — standalone diagnostic agent. Для воспроизведения размеров:
скомпилировать с classpath `trading-orderbook/build/classes/java/main`, собрать JAR
с `Premain-Class: ObjectSizes`, запустить `java -javaagent:<jar> -cp <jar>;<main-output> ObjectSizes`.
Итог в `object-sizes.tsv`; никакой библиотеки/agent в production или benchmark dependencies нет.

## Первоисточники

- [JMH 1.37 JavaFlightRecorderProfiler](https://github.com/openjdk/jmh/blob/1.37/jmh-core/src/main/java/org/openjdk/jmh/profile/JavaFlightRecorderProfiler.java): measurement window, flags и postprocessor.
- [OpenJDK 21 allocation sample implementation](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/jfr/support/jfrObjectAllocationSample.cpp): weight как разность счётчиков allocated bytes.
- [JDK 21 jfr CLI](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jfr.html): configure, summary, print.
