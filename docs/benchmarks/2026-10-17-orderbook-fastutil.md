# Эксперимент: только глобальный ID-index на fastutil

Дата: 2026-10-17. Все шесть пунктов эксперимента выполнены.
Аллокации уменьшились, но **ускорения в этом замере нет**.
Вариант оставлен в рабочем дереве как результат согласованного эксперимента;
его принятие как performance improvement не обосновано.

## 1. Baseline и гипотеза

Сохранён исторический GC-only baseline: 25 267 673 ± 531 478 events/s,
214,400272 B/event. Его исходный production commit:
`1fffe78f193e37bc83a0a4110412623f0ec38c51`.
Текущий parent commit эксперимента: `51fb15bf75869303dde100cb9e51918c0a4b06d2`.
Перед изменением production source hashes совпадали с сохранённым baseline.
Результаты, окружение, commit и исходники до замены скопированы в `before/`.
Первоначальные baseline и JFR артефакты не перезаписывались.

Гипотеза: primitive-key map уберёт boxing только глобального ID-index и его
HashMap.Node. В пятисобытийном lifecycle текущего workload на этот индекс приходятся
12 Long и два HashMap.Node. По ранее измеренным shallow sizes ожидаем снижение
на `(12×24 + 2×32)/5 = 70,4 B/event`: **214,4 → 144,0 B/event**.
Улучшение throughput заранее не обещалось.
Критерии: тесты и replay проходят; B/event снижается; целевые Long sites исчезают
или уменьшаются. Нельзя принимать вариант как ускорение при регрессии throughput.

## 2. Ровно одна замена представления

`OrderBook.levelsByOrderId`: `Map<Long, PriceLevel>/HashMap` заменён на
`Long2ObjectMap<PriceLevel>/Long2ObjectOpenHashMap`.
Использован `it.unimi.dsi:fastutil:8.5.18`, без настройки capacity/load factor.
JMH source set наследует main implementation dependencies, чтобы запускать реальный
production-код с fastutil в classpath. Benchmark source не менялся:
SHA-256 `6CCB69970DB1C7409854B66A5972344A3A528CE81025E30701D74C2FB2A5CAF8`.

Методы книги, PriceLevel/LinkedHashMap, ценовые TreeMap, Order и BookEvent не менялись.
Файл production.patch показывает полный production diff. Новых слоёв/модулей нет.
Проверка `javap` подтверждает вызовы `get(long)`, `put(long,Object)`, `remove(long)`
и `containsKey(long)`, а не boxed Map API.

По-прежнему single writer, без thread-safety; index остаётся приватной частью
OrderBook Aggregate Root. Default return value fastutil оставлено null, значения
PriceLevel в индексе никогда не null: прежние проверки отсутствия заявки работают.
Поиск ожидаемо O(1), операции таблицы амортизированы с возможностью rehash;
обращения к дереву уровней по-прежнему O(log P). FIFO и инварианты домена не менялись.

## 3. Correctness

Выполнен **clean build**, тесты действительно запущены:

| Suite | Запусков | Failures/errors |
|---|---:|---:|
| OrderTest | 16 | 0 |
| PriceLevelTest | 29 | 0 |
| OrderBookTest | 34 | 0 |
| OrderBookModelTest | 5 | 0 |
| BookSnapshotTest | 12 | 0 |
| Всего | **96** | **0** |

Покрыты пять событий, duplicate IDs, FIFO, best prices, atomic rejection,
snapshot/checksum и replay относительно независимой модели.
Во всех шести forks двух benchmark runs прошёл preflight с двумя replay,
проверкой ID-index и полным сравнением snapshots. Checksum прежний:
`ece2743988bba9757a7017554c8df21c9fb8f82bb8bc52be706fe3080f06df13`.

## 4–5. GC-only JMH и сравнение

Неизменный workload: 10 000 исходных заявок, 50 уровней на сторону, qty100,
1 000 подготовленных событий, seed20261017, по 20% каждого события.
3 forks, 5×1 s warmup, 5×1 s measurement, один поток, Throughput + `-prof gc`.
`OperationsPerInvocation(1000)`: единица op — событие, не batch.

| Метрика | Исторический HashMap baseline | Fastutil | Изменение |
|---|---:|---:|---:|
| Throughput, млн events/s | 25,268 ± 0,531 | 20,104 ± 1,519 | **−20,44%** |
| gc.alloc.rate.norm, B/event | 214,400272 | 144,000345 | **−32,84%** |
| gc.alloc.rate, JMH MB/sec | 5165,488 | 2760,353 | −46,56% |
| GC count, всего | 245 | 138 | −43,67% |
| GC time, всего ms | 128 | 74 | −42,19% |

Error throughput — стандартный JMH 99,9% CI, 15 measurement observations.
GC count/time — сумма measurement observations всех трёх forks, не среднее на событие.
JMH GC profiler использует MiB/s для своего обозначения MB/sec.
Снижение allocation rate в секунду включает **оба эффекта**: меньше B/event и меньше
обрабатываемых events/s. Поэтому B/event лучше изолирует эффект на allocations.

Средние throughput по forks, млн events/s:

- HashMap: 24,941 / 25,303 / 25,559.
- Fastutil: 21,358 / 18,824 / 20,130.

Вариант имеет больший разброс. Заявленные CI не пересекаются, но это сравнение
исторических прогонов, без чередующегося A/B контроля. Вывод: текущий fastutil run
медленнее сохранённого baseline; единственная причина регрессии не установлена.
Нельзя переносить вывод на все primitive maps и workloads.
Снижение allocations с высокой уверенностью соответствует ожидаемому механизму.

Тот же Corretto21.0.4+7, Gradle9.6.0/JMH1.37, G1, CPU i5-13600KF 14/20,
Windows11 10.0.26200 и физическая машина. JVM command-line flags GC-only runs совпали,
настроек GC/heap/affinity не добавлено. Частоты, питание, thermal state и scheduling
не контролировались. Исходное baseline environment содержит отдельное PrintFlagsFinal
наблюдение heap; фактические JFR forks до/после имеют одинаковые InitialHeapSize
536870912 / MaxHeapSize8552185856 и compressed oops. Это не запись effective heap
исторического GC-only fork. Все ограничения сохранены в environment/report.

## 6. JFR: проверка механизма

Отдельный диагностический прогон fastutil: 3 forks с той же allocations.jfc,
stackDepth64 и опциями профайлера, что предыдущий JFR эксперимент.
Его throughput 20,124 ± 2,897 млн events/s, 144,362 B/event;
**не смешиваем эти числа с GC-only сравнением выше**.

Три записи разобраны тем же AllocationAnalysis через JFR consumer API.
Как и прежде, сохранены raw и boundary-excluded таблицы: первый chronological sample
каждого потока исключён только из второй таблицы из-за pre-recording carry-in.
Поэтому weighted percentages не используем как точное разбиение B/event.

Сравнение `java.lang.Long` по ближайшему production allocation site:

| Site | До, samples | После, samples |
|---|---:|---:|
| OrderBook.requireLevel:188 | 2017 | 0 |
| OrderBook.requireFreeId:196 | 918 | 0 |
| OrderBook.add:57 (global put) | 736 | 0 |
| OrderBook.remove:70 (global remove) | 547 | 0 |

В production samples нового прогона нет HashMap.Node. Остались Long из PriceLevel
и price keys `OrderBook.add:50/56`, `replace:104`, а также Order и LinkedHashMap.Entry.
Long по-прежнему около 80,10% boundary-excluded weighted bytes: **относительная доля
не показывает абсолютную экономию**, тем более при biased sampling. Общий GC B/event
снизился точно на ожидаемые 70,4 B/event. В samples также есть небольшая доля Optional
(0,024% веса) — не основание для точного дополнительного accounting.
Отсутствие samples само по себе не доказывает отсутствие allocations; в данном случае
оно подкреплено primitive bytecode, изменением типа индекса и измеренным B/event.

## Артефакты и команды

Каталог [2026-10-17-orderbook-fastutil](2026-10-17-orderbook-fastutil/):
before/after source snapshots, source/dependency hashes, production.patch,
build.txt/tests.json, GC JSON/stdout, три JFR, JFR tables,
machine.json, environment.json и comparison.json.
Исторический baseline и предыдущие JFR записи сохранены без изменений.

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/corretto-21.0.4'
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
.\gradlew.bat clean build :trading-orderbook:jmhClasses --console=plain
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.OrderBookBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/NEW-fastutil-gc' --console=plain
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.OrderBookBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/NEW-fastutil-jfr' `
  '-PjmhJfrConfig=docs/benchmarks/2026-10-17-orderbook-jfr/allocations.jfc' --console=plain
java docs/benchmarks/2026-10-17-orderbook-jfr/AllocationAnalysis.java `
  docs/benchmarks/NEW-fastutil-jfr
```

Каждый новый запуск — в новую папку. Unit tests/другие benchmark не выполнялись
одновременно с измерениями. Оптимизации PriceLevel/TreeMap и новые эксперименты
автоматически не выполняются. Перед решением принять эту замену разумен отдельный
чередующийся A/B контроль и CPU-профиль: allocations объяснены, причина throughput-регрессии — нет.

Первоисточники: [fastutil type-specific maps](https://javadoc.io/static/it.unimi.dsi/fastutil-core/8.5.18/it/unimi/dsi/fastutil/longs/package-summary.html),
[опубликованный fastutil 8.5.18](https://central.sonatype.com/artifact/it.unimi.dsi/fastutil/8.5.18),
[JMH GCProfiler 1.37](https://github.com/openjdk/jmh/blob/1.37/jmh-core/src/main/java/org/openjdk/jmh/profile/GCProfiler.java).
