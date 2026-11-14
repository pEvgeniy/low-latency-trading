# LLT-002 — OrderBook baseline: 10 000 orders, 1 000 events

Дата: 17 октября 2026, Europe/Moscow. Baseline текущего production OrderBook без изменений его кода.

## Результат и единицы

| Метрика | Результат |
|---|---:|
| Throughput | **25 267 673 ± 531 478 events/s** |
| gc.alloc.rate.norm | **214,400272 B/event** |
| Throughput batch | 25 267,673 batches/s (производная величина) |
| Allocation batch | 214 400,272 B/batch (производная величина) |
| gc.alloc.rate | 5165,488 ± 108,618 MB/sec, единицы вывода JMH |
| gc.count | 245 за все measurement iterations всех forks |
| gc.time | 128 ms суммарного GC time за measurement iterations всех forks |

Throughput Error — половина 99,9% CI JMH: [24 736 195; 25 799 151] events/s.
15 measurement observations: 3 forks × 5 iterations. Min/max iteration throughput:
23 962 158 / 25 864 967 events/s. Это распределение throughput итераций, **не latency p50/p99**.

`@OperationsPerInvocation(1000)` нормализует JMH ops/s и GC B/op на одно событие.
Один вызов applyBatch выполняет все 1 000 событий; B/op здесь значит B/event, не B/batch.
B/event — среднее по фиксированной смеси, а не одинаковые аллокации у каждого типа события.
[Контракт JMH OperationsPerInvocation](https://github.com/openjdk/jmh/blob/1.37/jmh-core/src/main/java/org/openjdk/jmh/annotations/OperationsPerInvocation.java).

Это результат конкретного синтетического benchmark. Он не означает «реальный feed обрабатывается
со скоростью 25 млн сообщений/с»: здесь нет сети, decode, очереди, генерации/аллокации входных событий,
логирования, recovery, стратегии и E2E timestamps. В measured section входят цикл по массиву,
dispatch apply и соответствующие мутации production-книги.

## Исходное состояние и события

- Scope.Thread, 1 thread, одна книга на trial.
- 10 000 активных заявок с ID 1..10 000, по 5 000 на BUY и SELL.
- 50 уровней каждой стороны, 100 заявок на уровне; остаток каждой заявки 100,
  агрегат каждого уровня 10 000.
- BUY prices 10 000..10 049 ticks, SELL 10 100..10 149 ticks. Начальный best bid=10 049,
  best ask=10 100. FIFO задан порядком добавления ID.
- В Setup(Level.Trial) заранее создан BookEvent[1000], seed Java Random=20261017.
  Все цены берутся из существующих уровней; величины объёмов фиксированы.
- 200 последовательных цепочек по пять событий, по 20% каждого типа:
  ADD временного ID с quantity=100 → EXECUTE 25 → CANCEL_PARTIAL 25 →
  REPLACE новым ID с quantity=100 и сохранением стороны → DELETE нового ID.
- Для каждой цепочки seed выбирает сторону, исходный и целевой уровни. Временные ID
  10 001..10 400 свободны в начале batch и снова свободны в конце.

## Повторяемость без reset в измеряемом контуре

Каждая цепочка добавляет временную заявку в хвост, меняет только её и затем полностью удаляет.
Исходные 10 000 заявок не меняются, их FIFO сохраняется, агрегаты возвращаются к исходным.
Следовательно, каждый вызов начинает с одинакового **наблюдаемого доменного состояния**.
Количество активных заявок во время обработки 10 000–10 001, после batch ровно 10 000.
Все 100 исходных уровней сохраняются; ни создание, ни удаление ценового уровня этот baseline не измеряет.

Перед измерениями Setup выполняет batch дважды и проверяет полное равенство snapshots и checksum,
актуальность всех 10 000 записей глобального индекса и отсутствие временных ID. Повторное применение
тех же событий также проверяет, что ID можно повторно использовать. В трёх forks preflight прошёл,
baseline checksum одинаков:

```text
ece2743988bba9757a7017554c8df21c9fb8f82bb8bc52be706fe3080f06df13
```

Сообщения preflight сохранены в [launcher log](2026-10-17-orderbook-baseline-launcher.txt).
Setup также заранее прогревает необходимые размеры collections, но не отменяет JMH warmup.
Проверки snapshot/checksum выполняются только в preflight, а не на каждой measured invocation.
Во время замера состояние восстанавливается самой конструкцией batch; отдельного reset нет.

Это выбранная альтернатива Setup(Level.Invocation) с пересозданием 10 000 заявок: её расходы могли бы
загрязнить нормализованные allocations. Здесь события восстановления являются явной частью измеряемой
смеси DELETE/REPLACE, скрытой подготовки между вызовами нет. Не следует сравнивать этот результат
с reset-per-invocation workload без выравнивания границ измерения.

Ограничение: benchmark изменяет только временные заявки, а исходные 10 000 задают размеры/структуру книги.
Не проверяются долгоживущие изменения всей исходной книги, другие ratios, price-level churn,
невалидные события и реалистичность venue workload. Повторяется один и тот же подготовленный batch;
это благоприятный для прогрева synthetic balanced churn, а не универсальная производительность книги.

## Окружение и воспроизведение

- Base Git commit: `1fffe78f193e37bc83a0a4110412623f0ec38c51`.
- Measured tree dirty: benchmark и Gradle integration добавлены поверх base commit.
  Production src/main/java совпадает с commit (`git diff --exit-code` прошёл).
  Для точного воспроизведения сохранены исходники benchmark/build config и SHA-256,
  а также hashes production-файлов; один commit без новых benchmark-файлов недостаточен.
- JDK Amazon Corretto 21.0.4.7.1 (21.0.4+7-LTS), x86_64; Gradle 9.6.0; JMH 1.37.
- CPU Intel Core i5-13600KF, 14 cores / 20 logical processors.
- Windows 11 Pro 10.0.26200, видимая память 33 392 096 KiB, HypervisorPresent=True.
  Affinity, частоты, thermal/power policy не контролировались; системная активность не исключена.
- GC G1, default JVM ergonomics: InitialHeapSize=534 273 536, MaxHeapSize=8 548 376 576 bytes,
  compressed oops включены. Эти значения получены отдельным чтением default flags того же JDK,
  специально в fork не задавались. Флаги tuning, PrintCompilation/JFR не добавлялись.
- В forks только encoding/locale properties: -Dfile.encoding=UTF-8 -Duser.country=US
  -Duser.language=en -Duser.variant. Полный список есть в JSON/environment.
- Mode.Throughput, 5 warmup iterations × 1 s, 5 measurement iterations × 1 s,
  3 forks, 1 thread; profiler gc. Возвращается ссылка на изменяемую книгу как наблюдаемый результат.
- GC profiler overhead отдельно не оценивался. Выделяемые объекты production-кода входят в измерение,
  включая immutable Order, map entries, boxed IDs и результаты запросов внутри мутаций.
  Конкретная атрибуция байтов к классам не измерена — для неё нужен allocation profile.
- Подготовка книги/событий, Random и контрольные snapshots/checksum вне measured section.
  Production-код не изменялся и новые production dependencies не добавлены.

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/corretto-21.0.4'
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
.\gradlew.bat build :trading-orderbook:jmhClasses --console=plain
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.OrderBookBenchmark.*' `
  -PjmhOutputDir=docs/benchmarks/2026-10-17-orderbook-baseline --console=plain
```

Выбрать другую папку для нового запуска, чтобы не перезаписать baseline. jmhInclude задаёт regex;
без property запускается прежний ArraySumBenchmark. JMH source set теперь видит main output,
при этом test/build не запускают benchmarks. Подготовительная сборка прошла; существующие unit tests
были UP-TO-DATE, не запускались параллельно с измерением.

Артефакты: [JSON/rawData](2026-10-17-orderbook-baseline/results.json),
[JMH log](2026-10-17-orderbook-baseline/jmh.txt),
[окружение, commit, параметры и hashes](2026-10-17-orderbook-baseline/environment.json),
[benchmark source](2026-10-17-orderbook-baseline/sources/OrderBookBenchmark.java.txt),
[Gradle config](2026-10-17-orderbook-baseline/sources/build.gradle.kts.txt).

Это первая точка сравнения для строго такого же workload. Оптимизаций production и заявлений
об ускорении относительно другой версии в этом запросе нет.
