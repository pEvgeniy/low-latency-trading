# CPU/JIT diagnostics после проверки warmup

13 ноября 2026. Пользователь запросил commit предыдущей проверки и следующий
диагностический шаг. Warmup comparison закоммичен как `46e1e9db`.
Здесь изменена только performance infrastructure Codex; business/runtime defaults
не менялись. Цель:отделить owner CPU от ожиданий/GC и определить hot paths,
не объявляя JIT причиной только по совпадению времени компиляций.

## Методика

DIRECT/W2/CAPACITY/FIFO,2048measured+256localwarmup,seed2402,rate10000,
capacity1024,probes=true,scalar telemetry. В каждой JVM5disposable+3measured traces,
каждая на новых business instances с одинаковым initial state. Corretto21.0.4+7-LTS,
Windows11,heap256–768MiB. Между repeats нет System.gc или business history reuse.

Добавлен opt-in `llt.jfrPhase=true`:custom `org.hft.BenchmarkMeasurement` event
обрамляет только measured loop+drain,без seed/localwarmup/oracle/output.
Сохраняется ThreadMXBean owner CPU delta и measured elapsed в owner-cpu.properties,
в том числе без JFR recording. CPU read имеет конечную точность и небольшой overhead;
маркер чуть шире measured wall interval. Вывод CPU properties после измерений.
Default benchmark без свойства не создаёт event/counters. Новых threads/locks нет.

JFR settings основаны на bundled profile.jfc,Compilation threshold изменён со100ms
на0ms для полноты timeline,execution sampling10ms,stackdepth128.
Analyzer учитывает только main-owner samples внутри custom measured intervals.
Sample counts — статистическая оценка распределения,не точное per-method CPU time.
CompilationMXBean time — агрегат compiler work,его нельзя вычитать из elapsed.
GC reported time — не pause histogram и не вся concurrent collector work.

## Exploratory и восстановление после прерывания

Первый recording `default-0` дал позднюю median1509ms и не воспроизвёл slowdown.
Он сохранён как exploratory,с отдельным frozen binary `instrumented`.
В `instrumented-control` добавлен только post-measurement CPU properties output
и проверка этого output в test. Исходные snapshots не переписывались.

Во время запуска первого off-контроля локальные tools перестали отвечать.
`default-off-0` сохранил8phase outputs,но orchestration exit.json отсутствует;
он исключён из сравнения. После восстановления подтверждено отсутствие работающих
Java/Python процессов. Анализ JFR больше не выполнялся параллельно с нагрузкой.
Для проверки повторяемости выполнены две чистые пары full1/off1 и off2/full2.

Не сравниваем exploratory и контроль как A/B одного binary. Первоначальная догадка,
что именно JFR устраняет slowdown,не подтверждена:на контрольном binary slowdown
воспроизвёлся и с JFR,и без него. Запись меняет наблюдаемые числа,а количество
forks недостаточно для универсальной модели observer effect.

## CPU vs wall:чистый контроль

Каждая строка — отдельная JVM;поздние значения — median3measured repeats этой JVM:

| JVM | Первая trace wall,ms | Поздние wall,ms | Поздние owner CPU,ms | CPU/wall median | GC reported,ms | Compiler time,ms |
|---|---:|---:|---:|---:|---:|---:|
| JFR full1 | 2297,34 | 2846,99 | 2734,38 | 96,0% | 35 | 1 |
| Off1 | 1881,85 | 3198,59 | 3140,63 | 96,4% | 36 | 2 |
| Off2 | 2034,58 | 3058,75 | 2984,38 | 96,9% | 36 | 1 |
| JFR full2 | 1829,22 | 2790,09 | 2703,13 | 96,9% | 38 | 1 |

Median CPU и median wall считаются независимо,их отношение может отличаться от
median individual ratios. Поздние default costs≈1362–1562µs/event в этом контроле.
Owner CPU растёт вместе с wall,а не остаётся на уровне ранних traces.
Следовательно,основная наблюдаемая стоимость — CPU работы owner;длительное ожидание
само по себе картину не объясняет. Удалять из цифры только reported GC time нельзя.

В поздних measured JFR phases0recorded deoptimization events;компиляции ещё бывают,
но aggregate compiler time1–3ms. Deoptimization storm/длительная текущая компиляция
как прямое объяснение поздних секунд не подтверждены. Ранее скомпилированные versions,
heap/cache state и runtime effects остаются возможными факторами:точная причина
разницы ранних и поздних traces **не установлена**.

## Где owner расходует CPU

Exclusive sample grouping в поздних measured intervals (setup/oracle исключены):

| Группа | Full1,483samples | Full2,465samples |
|---|---:|---:|
| tracker.copy | 133(27,5%) | 125(26,9%) |
| risk.calculate | 197(40,8%) | 164(35,3%) |
| risk.commit | 46(9,5%) | 57(12,3%) |
| Остальное | 107(22,2%) | 119(25,6%) |

Суммарно три группы —77,8% и74,4% owner samples. Top leaves:HashMap.putMapEntries,
putVal/resize,ImmutableCollections.MapN.probe,HashIterator.nextNode,String.hashCode.
Это поддерживает выбор следующего изменения в копировании/recalculation state.
Проценты samples не обещают такой же процент ускорения при удалении участка.

[Full1 analysis](raw/default-full-1/analysis.json),[Full2](raw/default-full-2/analysis.json),
compilation timeline CSV и полные recordings находятся рядом с каждым analysis.

## Диагностическая проверка уровня JIT

Гипотеза:если slowdown связан с переходом на поздние compiler tiers,ограничение
доC1может изменить картину. Один отдельный full-recording fork выполнен с
`-XX:TieredStopAtLevel=1`;это контрфактическая диагностика,не runtime tuning.

Первая trace5562ms,поздняя median7125ms(3479µs/event),owner CPU6875ms,
GC reported35ms,allocation2255004B/event. Это хуже обычного tiered default,
поэтому отключать C2 ради ускорения оснований нет. Один fork не устанавливает,
какая именно compiled version меняет стоимость или почему. Default flags в системе
не изменены;другие tiers/CompileCommand/GC flags не перебирались.
[C1 analysis](raw/c1-full-1/analysis.json).

## Correctness и воспроизводимость

System build/preparePerformance/verifyIsolation PASS:68test executions,
failures/errors/skipped0. Новый recording test проверяет ровно один marker на
fresh trace,owner thread,положительные duration/CPU,охват measured interval и
соответствие CPU properties JFR event. [Финальный лог](validation-control.log),
[test summary](validation-summary.json). Main sources не менялись,повторный
отдельный simulationDemo в этом диагностическом шаге не запускался.

6valid forks(один exploratory,четыре matched default,один C1)×8=48valid traces:
correctnessPASS,2048sent/completed/fills,outstanding/gatewayQueued/rejected/notSent/
droppedExternal=0. Проверены48authority binary hashes и686frozen manifest entries.
Во всех checksum прежний:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Прерванный run не включён в эти48и явно отмечен в comparison.json.

[Summary48phases](summary.csv),[medians/exclusions/verification](comparison.json),
[raw](raw),[initial Java preflight](java-preflight.json),snapshots:
[initial](instrumented),[control](instrumented-control).
Сохранены команды запуска/export,exit codes,JFR JSON,recordings и jfc settings.
Tests/анализ CPU не выполнялись одновременно с четырьмя чистыми default forks
или C1 fork. Прочий OS noise не исключён.

Live [runner](../warmup-diagnostics/run.py),[analyzer](../warmup-diagnostics/analyze.py),
[summary verifier](../warmup-diagnostics/summarize.py). Runner capture создаёт frozen
snapshot,run запускает один bounded fork;не переиспользовать existing run directory.
Флаг recording full/off — единственная диагностическая разница двух default вариантов.
C1 только явно выбранный variant. Source copies и runner copies сохранены отдельно.

## Следующий небольшой кандидат

`PreTradeRiskManager.commit()` сейчас копирует bindings map,затем очищает active map
и ещё раз переносит все entries. При reserve candidate bindings уже построены
отдельно;при event/reconcile часто передаётся сама active map. Стоит проверить
возможность атомарно публиковать owner-held bindings reference вместо повторного
копирования,с тестами rejected candidates/aliasing/recovery. Это ещё не реализовано.
Tracker map copies и полный accounting recalculation остаются более крупными
кандидатами. Цель10000/s,<100µs,<1ms не достигнута;steady-state baseline пока не принят.
