# Шаг 4: reconciliation без detached tracker view

13 ноября 2026. По согласованному запросу Codex сначала проверил стоимость
`tracker.view()` в JFR, затем заменил его прямой owner-only проверкой.
Изменены только OrderLifecycleTracker и private risk reconciliation predicate.
Архивные результаты не переписаны, следующий шаг не начат.

## Гипотеза и profile

Ранее private `requiresReconciliation()` создавал detached tracker view/list,
а затем читал connected/halted и искал order recovery flags. Гипотеза:
проверка внутри tracker даст тот же ответ без O(n) временного списка.
Критерий принятия: correctness/replay PASS, одинаковый authority checksum и
снижение owner B/event во всех шести A/B-парах. Время проверяется отдельно.

В исходной JFR sampled allocation weight этого view caller —79 309 352 B
из5 222 599 032 B всей recording (около1,5%). Доля небольшая, поэтому
заранее не ожидалось устранение основной стоимости системы.
После изменения sampled weight `view()` под reconciliation —0;
другой caller `calculate()` остаётся. [Анализ до](profile-before-analysis.json),
[после](profile-after-analysis.json), [analysis script](../tracker-view-step4/analyze.py).
JFR weights статистические, включают warmup/oracle/final output и не подменяют
точные measured-phase owner counters. Процент sampled weight не обязан совпадать
с реальным allocation delta A/B.

## Изменение и контракт

`OrderLifecycleTracker.reconciliationRequired()` возвращает true, если tracker
disconnected, halted или хотя бы одна заявка требует reconciliation. Проверка
проходит непосредственно по внутренним immutable orders; наружу коллекции не выдаются.
Risk сохраняет своё условие mismatch и вызывает этот метод.

Сканирование остаётся O(n); дополнительная память O(1), временный список и stream
не создаются. Возможен O(1) iterator object; allocation-free всего пути не заявляется.
Нет нового cached flag/counter, нет изменения lifecycle transitions или journal.
Метод tracker подчиняется прежнему single-owner contract; вызовы из risk защищены
его существующим monitor, как и mutations. Новой синхронизации/lock order нет.
View API и его detached immutable contract сохранены для других callers.

## Валидация

`:trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo`
PASS:61test executions, failures/errors/skipped0, verifyIsolation PASS.
R1–R4 exact replay/oracles PASS, все четыре SHA-256 прежние.
[Лог](validation.log), [test summary](validation-summary.json).

Три новых tests сравнивают query с прежней view-based формулой после каждого
состояния, проверяют read-only поведение и равенство после copy/journal replay:

- empty tracker, disconnect/reconnect, halt/resume без заявок;
- pending New без recovery, order flags после reconnect, последовательное trusted
  reconciliation двух заявок (здоровая первая не скрывает flagged последнюю);
- LocalNotSent proof, terminal order без recovery, account halt и explicit resume.

Существующие readiness/recovery/UNKNOWN/inconsistent update tests также прошли.

## Тот же ограниченный A/B

Baseline classes/sources сверены с verified after шага3:
[baseline verification](baseline-verification.txt).
Общий [runner](../snapshot-step2/run.py) не менялся: DIRECT/W2/CAPACITY/FIFO,
seed2402,2048measured+256warmup,probes=true,scalar telemetry,capacity1024,
Corretto21.0.4+7-LTS,Windows11,heap256–768MiB. Fresh JVM на trial.
Три пары unpaced, затем три пары rate10000; внутри группы A/B,B/A,A/B.
Tests/JFR не запускались одновременно с A/B. Java CPU preflight за2s не обнаружил
activity; отсутствие прочего OS noise не гарантируется.

Медианы трёх trials каждого варианта, без объединения histograms:

| Метрика | Unpaced до | Unpaced после | 10 000 событий/с до | После |
|---|---:|---:|---:|---:|
| Вся пачка из2048, ms | 1957,08 | 1785,02 | 2056,28 | 1772,53 |
| Время пачки /2048, ms/event | 0,956 | 0,872 | 1,004 | 0,865 |
| Owner allocated B/event | 2 490 099 | 2 363 975 | 2 489 770 | 2 363 982 |
| p99 fullCycle, ms | 2,44 | 2,30 | 2,60 | 2,31 |
| p99 ingress, ms | 1925,19 | 1754,27 | 1822,43 | 1540,36 |
| p99 scheduledFullCycle, ms | 1926,23 | 1755,32 | 1824,52 | 1541,41 |
| GC count | 32 | 31 | 32 | 31 |

Allocations снизились на5,04–5,07% во всех шести парах, примерно на126KB/event.
Elapsed также ниже во всех парах:3,94–11,74% unpaced,7,83–15,18% при10000/s.
Критерий correctness+allocations принят; измерено локальное улучшение времени
конкретного finite-trace опыта. p99 fullCycle в трёх парах вырос, в трёх снизился:
стабильное улучшение tail latency не доказано, несмотря на меньшие медианы в таблице.

Все12trials:correctnessPASS;2048sent/completed/fills; outstanding/gatewayQueued/
rejected/notSent/droppedExternal=0. Все authority hashes равны прежнему:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены665frozen manifest entries и12authority binaries. Отдельные diagnostic
JFR trials тоже прошли oracle с тем же checksum; в таблицу A/B не включены.

Среднее ms/event здесь — elapsed с drain, делённый на число source events,
не среднее из fullCycle histogram. Rate10000 означает план подачи каждые100µs,
но всего событий2048. Тот же thread подаёт и обрабатывает события; ingress считает
опоздание фактической подачи от due time, не время в независимой внешней queue.
В unpaced режиме due times одинаковы и ingress показывает положение внутри пачки.

Около0,87ms/event и2,36MB allocations/event всё ещё много. Истории растут,
в transaction candidates копируются maps/journal; эта работа не менялась.
256warmup и growing finite trace не доказывают steady state; p99.9 имеет около2tail
observations и не используется для выводов. Сравнивать нужно текущие пары:
абсолютные времена предыдущих шагов получены в других запусках.

## Артефакты и повторение

[Raw12trials +2JFR recordings](raw), [summary.csv](summary.csv),
[парные разности/medians/verification](comparison.json), [run log](run.log),
[preflight](java-preflight.json), frozen binaries/sources/manifests: [before](before), [after](after).
Инструкция capture/build/tests/capture/compare сохранена в
[шаге2](../2026-11-13-snapshot-step2/README.md); output directory должен быть новым.
JFR export с `--stack-depth 128`, recording с `FlightRecorderOptions=stackdepth=128`.
[summarize.py](../snapshot-step2/summarize.py) рассчитывает A/B и проверяет hashes.

Следующий кандидат — копирование transaction history/state, уже заметное в profile.
Это отдельное изменение с требованиями к failure atomicity; здесь оно не реализовано.
