# LLT-002.5: A/B/A/B и разделение lookup/churn

**Решение при завершении LLT-002:** основной OrderBook возвращён к HashMap; fastutil
сохранён как opt-in эксперимент (`jmhBookVariant=primitive`, `testPrimitiveBook`).
По умолчанию JMH теперь boxed. Дальнейшее CPU profiling/матрицы остановлены по решению
пользователя. Ниже сохранены условия и результаты уже выполненного исследования.

2026-10-17. Выполнен первый согласованный эксперимент: воспроизводимость и два
контролируемых сценария. Production-код не менялся. Primitive map сохранена в commit
`03c3b6e981096dd7d4b05c4ca550d99c2a3c8610` и отдельной ветке
`codex/primitive-id-index-03c3b6e`. Исторический boxed baseline остаётся в `51fb15b`
и в исходных отчётах, ничего не откатывалось и не переписывалось.

## Вывод

В обеих соседних парах primitive-вариант **быстрее в lookup и медленнее в churn**.
Регрессия mixed workload воспроизводится в новом сравнении, но составляет 12–13%,
а не исторические 20,4%. Абсолютные числа обоих вариантов сейчас ниже исторического
baseline: сравнение только с прежними 25,27 млн events/s было недостаточным контролем.
Причина общей смены абсолютного throughput не установлена.

Это сужает поиск к пути мутаций и сочетанию операций, но ещё не выделяет вклад
put, remove, hash mixing, probing, JIT, branch/cache misses.
**Фактических перемещений существующих ключей после ADD/DELETE здесь не обнаружено.**
Поэтому гипотезу «всё замедлилось из-за дорогих сдвигов записей» эти данные не подтверждают.
Дополнительное сканирование при delete существует; его CPU-cost отдельно не измерен.

## Организация A/B

- A — исходный OrderBook с `HashMap<Long, PriceLevel>` из замороженного source snapshot.
- B — неизменённый production OrderBook с `Long2ObjectOpenHashMap` (fastutil8.5.18).
- Последовательность: **A1 → B1 → A2 → B2**, без одновременных нагрузок/тестов.
- В каждом run три benchmark × 3 forks, 5×1 s warmup, 5×1 s measurement, один поток,
  Throughput + GC profiler. Всего 36 fork JVM, около 6 минут 21 секунды.
- Один JDK Corretto21.0.4+7, JMH1.37/Gradle9.6.0, G1, Windows11/i5-13600KF14/20.
  Явные JVM flags не менялись. Affinity, частоты и thermal state не контролировались.
- Для A отдельная Gradle-задача компилирует только старый OrderBook в отдельную
  output directory, стоящую первой в classpath. Все остальные классы и dependencies
  (включая fastutil JAR) одни и те же. В измеряемом коде нет переключателя реализации.
- В setup отражением проверяются реальная map class и CodeSource; это не входит
  в timed methods. Во всех шести scenario forks каждого run выбран верный индекс.
- Исходный OrderBookBenchmark не менялся; его SHA-256 прежний:
  `6CCB69970DB1C7409854B66A5972344A3A528CE81025E30701D74C2FB2A5CAF8`.

`testBoxedBook` запускает тот же набор тестов с boxed classpath overlay.
Clean build реально запустил 96 тестов B и 96 тестов A; ошибок/пропусков нет.
Новых доменных interfaces, factories, constructors и флагов в книге не добавлено.

## Сценарии и корректность

Исходная книга во всех случаях: 10 000 заявок, ID1..10000, qty100,
50 уровней на сторону, прежние цены BUY10000..10049/SELL10100..10149.

**Lookup-heavy:** 1000 заранее подготовленных ID: 500 существующих и 500 отсутствующих
(из диапазона10001..20000), shuffled в setup с seed20261017. Метод вызывает public
`book.find(id)` и возвращает сумму найденных ID: **2510818**. Состояние не меняется.
Единица JMH op — **один lookup**. Измерение включает global-index lookup, PriceLevel
lookup при попадании, Optional/query path и loop; это не прямой microbenchmark одной map.

**Churn-heavy:** 500 немедленных пар ADD/DELETE временных ID10001..10500, всего1000
заранее созданных событий, стороны/существующие цены выбираются в setup тем же seed.
Размер книги10000/10001, уровни не создаются и не удаляются. Каждый batch восстанавливает
исходные заявки/FIFO. Единица op — **одно событие**, а не пара; ADD и DELETE измеряются
вместе, их отдельную стоимость эти результаты не показывают.

**Mixed:** исходный неизменённый batch из200 lifecycle ADD→EXECUTE→CANCEL_PARTIAL→
REPLACE→DELETE, 1000 событий, те же ID/seed, по20% каждого типа. Один op — событие.

Setup новых сценариев дважды проигрывает churn и проверяет полные snapshots/checksum,
каждый исходный ID в глобальном индексе и отсутствие временных ID. TearDown Trial
повторяет проверки. Выделение snapshots/генерация Random/events вне measured methods.
Preflight и final checks всех forks прошли. Checksum каждой baseline книги прежний:
`ece2743988bba9757a7017554c8df21c9fb8f82bb8bc52be706fe3080f06df13`.

Это single-threaded проверка public L3 reconstruction, не matching/OMS и не E2E latency.

## Результаты

Throughput в миллионах ops/s. Error — JMH99,9% CI для соответствующего run из15
measurement observations; четыре runs не объединялись в искусственный общий CI.
Сравнение между разными сценариями по абсолютным ops/s не показывает стоимость одной map.

| Сценарий | A1 boxed | B1 primitive | A2 boxed | B2 primitive |
|---|---:|---:|---:|---:|
| Mixed, events/s | 12,368 ±0,221 | 10,871 ±0,210 | 12,241 ±0,124 | 10,627 ±0,179 |
| Churn, events/s | 12,827 ±0,234 | 11,589 ±0,149 | 13,035 ±0,359 | 11,512 ±0,375 |
| Lookup, lookups/s | 44,290 ±0,873 | 51,267 ±0,802 | 44,675 ±0,556 | 51,213 ±0,375 |

| Сценарий | B1/A1 throughput | B2/A2 throughput | A B/op | B B/op |
|---|---:|---:|---:|---:|
| Mixed | −12,10% | −13,19% | 214,40 | 144,00 |
| Churn | −9,65% | −11,69% | 176,01 | 112,01 |
| Lookup | +15,75% | +14,63% | 43,67 | 19,83 |

CI соседних A/B пар не пересекаются во всех трёх сценариях; направление эффекта
повторилось дважды. Это локальное воспроизведение на данном workload, а не гарантия
производительности для всех ID distributions, размеров книги и машин.
В summary.json/TSV сохранены также per-fork means, GC count/time и allocation rate.
Снижение allocation rate само по себе не доказывает снижение CPU cost.

## Структура таблицы: отдельная диагностика после всех JMH

`InspectIndex.java` использует **те же compiled fixtures и prepared events** новых
сценариев. Выполняется в отдельной JVM после всех замеров. Reflection/array copies
не добавлены в production или timed code. Diagnostic-only `--add-opens java.base/java.util`
позволяет прочитать HashMap internals и не применялся к JMH forks.

| Наблюдение | HashMap | Fastutil |
|---|---:|---:|
| Слоты/buckets | 16384 | 16384 |
| Активные заявки | 10000 | 10000 |
| Фактическая заполненность | 0,61035 | 0,61035 |
| Configured load factor | 0,75 | 0,75 |
| Threshold расширения | 12288 | 12288 |
| Изменения backing array за1000 событий | 0 | 0 |

HashMap initial state: 10000 занятых buckets, max chain length1. Последовательные
ID здесь особенно благоприятны для распределения HashMap; эквивалентный случай
случайных full-width long IDs пока не запускался.

Для fastutil при тех же1000 lookup queries, через фактический HashCommon.mix и key array:

- hit: среднее **1,926** проверенных слота, max26;
- miss: среднее **3,556**, max49;
- successor scan удаления: среднее **2,518** слота, max31, включая завершающий пустой;
- после каждой из500 пар массив ключей **полностью совпадает** с состоянием перед ADD.

Counts слотов вычислены standalone по структуре таблицы, а не сняты performance counters;
они не являются CPU cycles/branch misses. Каждое обращение к backing array после
события проверено: rehash/resize в данном batch не происходит.

В immediate ADD/DELETE последний вставленный ключ удаляется до других вставок:
последующий scan может проходить занятые слоты, даже если ни один существующий ключ
перемещать не требуется. Поэтому «shiftKeys вызывается» и «много записей сдвигается»
здесь разные утверждения. Факт наличия scan не доказывает, что именно он дал всю регрессию.
Оба diagnostic replay также прошли baseline/index/snapshot проверки.

## Решение и границы следующего эксперимента

Универсально принимать primitive map как ускорение сейчас нельзя: для исходного
mixed workload повторяется регрессия, хотя allocation reduction подтверждена.
Сохранён экспериментальный вариант и воспроизводимый boxed baseline; production
на этом шаге не переписывался. Убирать PriceLevel boxing или менять Order сейчас
означало бы смешивать гипотезы.

Из полного плана выполнены A/B-воспроизведение, lookup/churn isolation и read-only
проверка текущих capacity/rehash/probes. **Не выполнены и не объявляются выполненными:**
матрица capacity/load factors, случайный набор book IDs, раздельное измерение ADD/DELETE,
CPU JFR/hardware counters. Выбор P-core affinity и новые JVM flags не применялись.

Следующий узкий эксперимент — разделить map mutation path и снять CPU samples при
churn, сравнив вклад HashCommon.mix/find/put/remove/shiftKeys с HashMap path. Для
CPU-costs/hardware events нужен отдельный измерительный план; Java samples не дают
значений branch/cache misses. Затем можно проверить ID distribution и capacity
отдельными контролируемыми экспериментами. Автоматически они не запускались.

## Воспроизведение / provenance

Артефакты в [2026-10-17-orderbook-investigation](2026-10-17-orderbook-investigation/):
source snapshots, environment/hashes, build/tests, четыре JMH JSON/stdout,
timeline, summary, pair comparisons, validation и standalone structural diagnostics.

```powershell
.\gradlew.bat clean build :trading-orderbook:testBoxedBook :trading-orderbook:jmhClasses --console=plain
& ./docs/benchmarks/2026-10-17-orderbook-investigation/RunAlternating.ps1 `
  -OutputRoot docs/benchmarks/NEW-investigation
& ./docs/benchmarks/2026-10-17-orderbook-investigation/Summarize.ps1 `
  -Root docs/benchmarks/NEW-investigation
```

Для отдельного run использовать `-PjmhBookVariant=boxed` или `primitive` и regex
`-PjmhInclude=org.hft.benchmarks.OrderBook.*Benchmark.*`. По умолчанию primitive;
build/test не запускают benchmarks. Исходный baseline overlay читается из сохранённого
pre-fastutil source snapshot; при будущих изменениях API его совместимость надо проверять.

Для InspectIndex source launcher classpath: main output, jmh output, fastutil8.5.18
JAR и jmh-core1.37 JAR; для boxed перед ними поставить classes/java/jmhBoxedBook.
Пример: `java --add-opens java.base/java.util=ALL-UNNAMED -cp <classpath> <InspectIndex.java>`.
Полный classpath строится из локальных Gradle dependencies; agent не нужен.

Первый запуск script не дошёл до Gradle/JMH из-за `|` в regex через Windows bat;
ошибка сохранена в initial-command-error.txt. Исправленный regex без pipe использован
во всех четырёх успешных runs; измерения не отбрасывались и не заменялись.

Проверка конфигурации подтвердила одинаковые JDK/JVM arguments, число forks/threads
и длительности iterations во всех12 benchmark results. Production diff пуст.
Gradle build успешен; в логе есть предупреждение об устаревающих Gradle features,
оно не является ошибкой тестов или JMH.

Первоисточники: [fastutil type-specific API 8.5.18](https://javadoc.io/static/it.unimi.dsi/fastutil-core/8.5.18/it/unimi/dsi/fastutil/longs/package-summary.html),
[OpenJDK JMH](https://github.com/openjdk/jmh),
[fastutil open-hash-map source template](https://github.com/vigna/fastutil/blob/master/drv/OpenHashMap.drv).
Точное поведение версии8.5.18 дополнительно проверено по её локальному sources.jar
(SHA-256 `65223A891CB0B1AD3F444794A00EE458BF31780658B54C2D41192AD4CF3ECE67`),
а не перенесено с текущей master без проверки.
