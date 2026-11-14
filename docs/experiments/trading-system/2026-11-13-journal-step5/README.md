# Шаг 5: immutable journal prefix для transaction candidates

13 ноября 2026. Пользователь закрепил [практический ориентир](../performance/targets.md)
и согласовал следующий небольшой шаг оптимизации. Реализация Codex.
Изменено только представление ExecutionJournal и его fork в tracker.copy();
transaction maps, risk calculations, lifecycle rules и matching сохранены.

## Гипотеза и критерий

Раньше tracker.copy() материализовал весь journal как List, затем переносил записи
append-вызовами в новый ArrayList. Это происходило при подготовке candidate до
проверки/commit и требовало O(history length) времени и временной памяти.

В диагностической JFR journal внутри tracker.copy() имеет sampled allocation
weight520 082 744B из4 961 949 112B всей recording. Гипотеза: O(1) fork immutable
prefix уменьшит allocations, сохранив изоляцию отвергнутых candidates и replay.
Критерий: correctness/replay PASS, одинаковые authority states и снижение owner
B/event во всех шести парах; время и p99 рассматриваются отдельно.

## Представление и атомарность

Journal теперь имеет mutable owner handle (tail,size) и внутренние immutable nodes
(entry,previous). Copy создаёт независимый handle на тот же immutable prefix.
Append создаёт один новый node только для своей ветки; старые nodes не изменяются.
При отклонении candidate его новые nodes не становятся частью активного journal.
Maps tracker пока копируются по прежним правилам до commit.

Fork/append —O(1), size —O(1). Public entries() по-прежнему возвращает detached
immutable chronological List, материализуемый заO(n); заполнение массива идёт
итеративно с конца, без recursive traversal. Snapshot API и replay order сохранены.
Checked size increment и node allocation выполняются до публикации handle updates;
VM failures по прежнему не входят в domain failure atomicity contract.

Thread-safety прежняя: tracker/journal требуют одного owner либо существующего
risk monitor. Immutable prefix sharing не делает mutable handles thread-safe;
новых threads/locks/happens-before protocols нет. Node values — прежние immutable
event records, которые и раньше разделялись между копиями коллекций.

Tradeoff: на каждый append теперь есть отдельный node, retained overhead на событие
может быть выше, чем у одной плотно заполненной ArrayList. Чтение всей истории
проходит pointer chain, поэтому locality хуже массива. Retained heap отдельно
не измерялся; данный шаг не решает bounded history retention. Уменьшение cumulative
allocations не означает уменьшение retained heap. Все journal entries сохраняются.

## Валидация

`:trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo`
PASS:65test executions, failures/errors/skipped0, verifyIsolation PASS.
R1–R4 exact replay/oracles PASS с прежними четырьмя SHA-256.
[Лог](validation.log), [test summary](validation-summary.json).

Четыре новых tests проверяют:

- независимое append на parent/branch/nested copy, chronological order, immutable старый snapshot и replay;
- portfolio-rejected candidate после candidate.on не публикует journal/reservation/orders;
- invalid report не попадает в journal; публикуется только предусмотренный recovery Halt;
- 30 000 connection events: iterative materialization/replay, fork и отсутствие изменений parent.

Внутренние prefix nodes наружу не выдаются. Existing tests продолжают проверять
deduplication, LocalNotSent, UNKNOWN send, halt/reconciliation и explicit reset.

## Тот же ограниченный A/B

Frozen baseline source/classes совпадают с verified after шага4:
[verification](baseline-verification.txt). [Runner](../snapshot-step2/run.py) прежний:
W2/DIRECT/CAPACITY/FIFO,2048measured+256warmup,seed2402,scalar telemetry,probes=true,
capacity1024,Windows11,Corretto21.0.4+7-LTS,heap256–768MiB. Fresh JVM на trial.
По3пары для rate0 и10000, порядокA/B,B/A,A/B; группы rate выполнялись последовательно.
Tests и JFR не выполнялись одновременно с A/B. Java CPU preflight за2s не показал
activity, прочий host noise не исключён.

Медианы трёх trials каждого варианта (histograms между trials не объединялись):

| Метрика | Unpaced до | После | 10 000 событий/с до | После |
|---|---:|---:|---:|---:|
| Вся пачка2048,ms | 1811,48 | 1627,33 | 1787,04 | 1618,30 |
| Пачка/2048,µs/event | 884,51 | 794,59 | 872,58 | 790,19 |
| Owner allocated B/event | 2 363 991 | 2 099 202 | 2 363 979 | 2 099 198 |
| p99 fullCycle,ms | 2,25 | 2,09 | 2,19 | 2,05 |
| p99 ingress,ms | 1782,58 | 1603,27 | 1553,99 | 1392,51 |
| p99 scheduledFullCycle,ms | 1783,63 | 1604,32 | 1555,04 | 1393,56 |
| GC count | 31 | 27 | 31 | 27 |

Allocations ниже на11,20–11,23% во всех шести парах (около265KB/event).
Elapsed ниже в каждой:8,65–10,51% unpaced и5,38–13,35% при10000/s.
Критерий принят; ускорение локально измерено для этого finite-trace опыта.
p99 fullCycle ниже в5парах и выше в1; устойчивый tail-latency target не доказан.

Все12trials:correctnessPASS;2048sent/completed/fills; outstanding/gatewayQueued/
rejected/notSent/droppedExternal=0. Authority checksum прежний во всех:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены668manifest entries и12authority binaries. В контрольном JFR после
изменения sampled journal-within-tracker-copy weight=0, это не заявление о нулевых
allocations всего fork. Остались map copies. [JFR до](profile-before-analysis.json),
[после](profile-after-analysis.json), [анализатор](../journal-step5/analyze.py).
Sampled whole-recording веса включают warmup/oracle/final output; не смешиваем их
с точными measured-phase allocation counters. JFR trials отдельно от A/B, oracle PASS.

## Ограничения и цель

Пачка/2048 — средняя стоимость по elapsed с drain, не среднее fullCycle histogram.
Rate10000 — план подачи каждые100µs, не количество событий. Подача и обработка
в одном thread: ingress считает опоздание подачи от due time, а не отдельную
внешнюю queue. ScheduledFullCycle включает это опоздание. Unpaced due times
равны старту, поэтому ingress там показывает положение события внутри пачки.

Цель **ещё не достигнута**:≈790µs/event против бюджета<100µs, scheduled p99≈1394ms
против цели<1ms. Истории/maps продолжают расти. 256warmup/2048events/3пары не
доказывают steady state или устойчивую нагрузку; p99.9 имеет около2tail observations.
Сравниваем только текущие pairs, а не абсолютные числа разных исторических запусков.

## Артефакты

[summary.csv](summary.csv), [парные разности/medians/hash verification](comparison.json),
[run log](run.log), [preflight](java-preflight.json), [raw12trials+2JFR](raw),
frozen binaries/source snapshots/manifests: [before](before), [after](after).
Повторение: capture before, изменение/build/tests, capture after, compare в новом output
directory; [инструкция runner](../2026-11-13-snapshot-step2/README.md).
[summarize.py](../snapshot-step2/summarize.py) проверяет manifests/authority и считает пары.
JFR recording/export stack depth128; analyzer принимает JSON из `jfr print`.

Следующий кандидат — map copies в tracker/risk transaction state. Они ещё не менялись;
их устранение требует отдельного разбора failure atomicity, deduplication и rollback.
