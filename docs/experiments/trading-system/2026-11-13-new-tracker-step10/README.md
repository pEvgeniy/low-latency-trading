# Шаг 10: New reservation без полного tracker.copy

В текущем прогретом W2 A/B median средняя стоимость **565,16 → 388,25 µs/event**,
allocations **698921 → 503064 B/event**. Копирования tracker **2048 → 0**.
Correctness и checksum сохранены. Цель <100 µs/event и scheduled p99 <1 ms
пока не достигнута; стоимость продолжает расти внутри trace.

## Гипотеза и критерий принятия

В JFR шага 9 около 32% late owner CPU samples приходилось на tracker.copy,
который оставался в reserveNew. Гипотеза: подготовка одной New заявки и journal
fork вместо копирования четырёх растущих tracker indexes снизит allocations
и время W2. Проценты CPU samples не задают ожидаемый процент ускорения.

Принимаем изменение, если correctness/replay остаются прежними, копирование
tracker в этом W2 trace исчезает, а allocations устойчиво уменьшаются во всех
трёх независимых A/B парах. При нарушении атомарности, ID/dedup semantics или
checksum изменение отклоняется. Время оценивается отдельно с учётом JVM/OS noise.

## Изменение и контракт

`OrderLifecycleTracker.PreparedNew` содержит immutable OwnOrder и отдельный
journal handle с общим immutable prefix. prepareNew проверяет halted/connected,
reconciliation и уникальность request ID, создаёт кандидата без изменения live
maps/journal. orders() строит detached immutable полный список для accounting,
сохраняя insertion order и добавляя New в конец.

В risk.reserveNew до публикации выполняются прежний полный calculator, все
portfolio limits и создание capability/Slot. Затем под тем же risk monitor
commitNew проверяет owner/version/отсутствие ID, добавляет две index entries и
принимает подготовленный journal. Risk публикует bindings/accounting/reservation
без callbacks или unlock. VM allocation failures исключены из исходного контракта.
Монитор сохраняет check+reserve linearization и happens-before между его callers;
сам tracker остаётся single-owner и не получает отдельной thread-safety гарантии.

Прямой tracker.on(New) и journal replay используют тот же prepare/commit путь.
Чужой, повторно применённый или устаревший план отклоняется до mutation. Любое
успешное промежуточное событие увеличивает journal version. Отброшенный план
не расходует ID и не создаёт reservation.

New больше не копирует orders/requestRoots/reports/nativeReports. Подготовка
по-прежнему сканирует reconciliation; preview, полный accounting и копирование
account bindings остаются O(n). Средняя вставка двух tracker entries ожидаемо O(1),
с возможным resize. Retention истории, matching и strategy не менялись.
Полное tracker.copy остаётся для Cancel/Replace, LocalNotSent и recovery paths.

## Проверки

`validation.log`: :trading-system:build, preparePerformance, simulationDemo PASS;
86 test executions, failures/errors/skipped=0; verifyIsolation PASS. R1–R4 сохранили
checksums шага 9. Новые четыре tests проверяют discard/retry, immutable preview,
независимость старого fork, replay, чужие/stale plans после Connection/Halt,
коллизию с Cancel request ID и отказ полного accounting по overflow без публикации
с последующим успешным retry того же ID после освобождения предыдущего резерва.
Прежние tests покрывают portfolio rejection, account bindings, reports и recovery.
JUnit XML сохранены в tests/, totals — verification.json. Побайтово проверено
совпадение before main Java sources с after шага 9.

## Результаты

| Пара JVM | Before µs/event | After µs/event | Снижение времени | Before B/event | After B/event | Снижение allocations |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 565,16 | 267,99 | 52,58% | 701185 | 503352 | 28,21% |
| 1 | 558,38 | 404,34 | 27,59% | 698729 | 502095 | 28,14% |
| 2 | 578,06 | 388,25 | 32,84% | 698921 | 503064 | 28,02% |
| Median fork medians | 565,16 | 388,25 | 31,30% | 698921 | 503064 | 28,02% |

Средняя стоимость получена делением времени **всех 2048 событий с drain**, а не
одной заявки. Median batch elapsed 1157,45 → 795,14 ms. B/event относится к
allocations trading owner, а не retained heap или размеру одного объекта.

Timing улучшился во всех парах, но разброс after fork medians 268–404 µs/event
остаётся заметным; причина самого быстрого fork отдельно не установлена.
Устойчивое снижение B/event и исчезновение копирований подтверждают механизм
изменения. Нельзя переносить точный процент ускорения на другой history size,
W1/W3/другой transport или на production. Проценты прежних серий не суммируются.

Отдельные probe runs, в каждой late фазе:

| Operation | Before calls / entries | After calls / entries |
|---|---:|---:|
| tracker.copy | 2048 / 10481664 | 0 / 0 |
| risk.calculate | 6144 / 2630656 | 6144 / 2630656 |
| risk.commit | 6144 / 0 | 6144 / 0 |

2048 полных New calculations посещают 2622464 order states; 4096 report deltas
учитывают ещё 8192 before/after states. Здесь entries — диагностическое число
обработанных состояний/переносимых map entries, не число уникальных заявок.
Counters включены только в probe JVM; их elapsed не используются для основного A/B.

Рост стоимости сохраняется. Medians по девяти late timing traces каждого варианта:

| Метрика | Before | After |
|---|---:|---:|
| Первые 256 событий, µs/event | 171,50 | 154,90 |
| Последние 256 событий с drain, µs/event | 1099,11 | 592,16 |
| Первое окно, B/event | 228923 | 170553 |
| Последнее окно, B/event | 1159865 | 829508 |
| fullCycle p99, µs | 1593,34 | 914,43 |
| scheduledFullCycle p99, ms | 935,33 | 580,39 |

Это medians отдельных window costs и отдельных trace percentiles, не pooled
histogram и не medians fork medians основной таблицы. Window costs включают
boundary overhead; последнее окно также включает drain. Они не являются
индивидуальными request percentiles. fullCycle не включает начальную lateness;
scheduledFullCycle включает её и остаётся на сотнях ms. Цель по tails не выполнена.

Всего 64 valid traces (16 probe +48 timing); в каждом 2048 sent/completed/fills,
0 rejected/notSent/dropped/outstanding/queued-at-end. Проверены 64 authority binaries
и 706 frozen manifest entries. Единый authority SHA-256:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Window sums равны whole-phase elapsed и owner allocated bytes во всех 64 traces.

Сырые результаты и таблицы: [comparison.json](comparison.json),
[summary.csv](summary.csv), [forks.csv](forks.csv), [probe-summary.csv](probe-summary.csv),
[windows-and-tails.csv](windows-and-tails.csv). Критерий correctness/counts/allocations
выполнен. Следующий кандидат — полный New accounting; в этом шаге он не изменён.

## Протокол

Before собран из commit 031604cc до изменений; after — текущие sources.
Compiled classpaths и sources заморожены в before/after с SHA-256 manifests.
Baseline build log: baseline-validation.log.

DIRECT/W2/CAPACITY, FIFO, rate=10000, count=2048, local warmup=256, capacity=1024,
seed=2402, scalar telemetry. Каждая JVM выполняет пять disposable prewarm traces,
затем три measurement traces; business state каждый раз новый. Одинаковые JVM
flags: Xms256m/Xmx768m, без JFR или изменения JIT settings. Window=256 в обоих
вариантах. Пять traces не доказывают steady state JVM.

Отдельная probe JVM на вариант с transactionDiagnostics=true. Основной timing:
три независимые пары JVM, порядок before/after, after/before, before/after;
transactionDiagnostics=false. Сначала median трёх late repeats внутри JVM,
затем сравнение пар и medians трёх fork medians. Tests и другие benchmark
нагрузки во время timing не запускались. Preflight проверил отсутствие активной
Java CPU нагрузки; это не исключает OS noise.

Среднее время = elapsed measured loop+drain / 2048 исходных событий. Это не время
одного запроса по histogram. Offered расписание — один event каждые 100 µs;
один owner может опаздывать относительно него. Throughput и target p99 требуют
отдельного принятия; короткий trace не доказывает устойчивые 10000 событий/s.

## Воспроизведение

Из корня репозитория, до/после изменения собранных sources:

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# После реализации и проверок — capture --variant after в тот же новый каталог.
python docs/experiments/trading-system/new-tracker-step10/run.py --output <NEW-RUN-DIR> --variant before --kind probe --fork 0
python docs/experiments/trading-system/new-tracker-step10/run.py --output <NEW-RUN-DIR> --variant after --kind probe --fork 0
# Далее --kind timing: пары 0..2 в указанном выше порядке.
python docs/experiments/trading-system/new-tracker-step10/analyze.py <NEW-RUN-DIR>
```

Существующие raw/sources/classpaths/manifests не перезаписывать. Exact runner и
analyzer сохранены также рядом с этим отчётом; каждый fork содержит command.json,
exit.json, stdout.log, sequence.csv, phase summaries/windows/latencies и authority.
