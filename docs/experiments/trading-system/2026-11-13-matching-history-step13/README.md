# Шаг 13: matching history delta без копирования ID/request sets

Текущий warmed W2 A/B: **245,67 → 206,65 µs/event** и
**217752 → 94471 B/event** по medians independent fork medians. На prepared history8192
State.copy выделяет **788800 → 1864B**, при сохранении двух активных заявок и обеих
historical sets. Correctness сохранена; общий target<100µs/event ещё не достигнут.

## Гипотеза и критерий

History Growth Profiling подтвердил historical usedIds/requests копии внутри
MatchingEngine.State.copy: около789KB приN8192, хотя активных orders2. Удаление
этих копий должно снизить allocations W2, сохраняя transactional active-book copy.
Bindings patch из шага12 включён одинаково в before/after; ledger/readiness не меняются.

Критерий: historical dedup, failure atomicity, counters/events/outbox/replay и
exact authority/checksums прежние; State.copy allocations при8192 перестают
зависеть от history и падают ниже4KB при activebook2; основной A/B снижает
allocations во всех3парах. Timing оценивается отдельно, не обещается из CPU samples.

## Модель транзакции

State.copy продолжает клонировать **все активные nodes/levels/index и counters**.
usedIds/requests — общие owner-internal sets, до commit они не меняются. RequestKey
проверяется contains и передаётся в commit как отложенная вставка. Для New candidate
имеет overlay pendingNewId (positive ID,0 означает отсутствие). Membership invariant
проверяет committed set плюс overlay. Committed/live states всегда pendingNewId0.

Сопоставление, все цены/allocations, checked arithmetic, verify(candidate), increment
nextBatch и создание immutable MatchResult выполняются **до** изменения sets.
Лишь после этого commit вставляет новый ID (если New) и request, очищает overlay,
публикует State и outbox. В этой части нет policy/sink callbacks или fallible
business validation; String/Long/RequestKey keys используют внутренние equality/hash.
VM allocation failures исключены из исходного контракта.

Поэтому поздний отказ после fills/перемещения Replace затрагивает только detached
активную книгу, counters и local event list; обе live histories остаются прежними.
Undo log не требуется: active book всё ещё transactional copy, а history имеет
bounded delta0/1 ID +1request. Не добавлялись rollback mutations live book или
исключения из invariant checks. Для live verify overlay пуст, смысл membership прежний.

Все active State references private, immutable snapshots/events/outbox не содержат
эти sets. Старый State не выдаётся наружу. Single-owner/reentrancy контракт прежний;
thread safety или happens-before для concurrent callers engine не добавляются.
AllocationPolicy остаётся pure/stateless по прежнему контракту. Publication sink
вызывается отдельно через прежний publishNext, с прежним retry/blocking поведением.

Copy теперь O(active orders+levels), а не O(history+activebook). Membership checks
и history inserts expected/amortizedO(1), возможен resize. Historical IDs/requests
по-прежнему хранятся весь epoch; memory retention не решена и pruning не вводился.
Полная стоимость engine.apply всё ещё зависит от active book и matching work;
E2E по-прежнему содержит растущие tracker scans и ledger copies.

## Измерения

Основной A/B: frozen before/after sources/classes, DIRECT/W2/CAPACITY, rate10000,
count2048,warmup256,capacity1024,seed2402,FIFO,scalar telemetry,windows256.
3independent JVM pairs A/B,B/A,A/B,5disposable prewarm+3late traces/fork с fresh
business state. Heap256m–768m, без agent/JFR/transaction timers/JIT flag changes.
Median3late/fork, далее median3fork medians; это не steady-state acceptance.

Отдельный corrected HistoryGrowth agent на prepared N0..8192:3fresh samples/size/
variant, по1New→fill cycle N→N+1, activebook2, setup/checker/replay вне measurement.
Agent wall/bytes не смешиваются с основным timing; его overhead отмечен отдельно.
History counters и authority проверяют, что history не исчезла и workload прежний.

## Correctness

`validation-guard-final.log`: system build, preparePerformance, simulationDemo,
verifyIsolation PASS. **100test executions**, failures/errors/skipped0; XML в tests/,
totals в verification.json. R1–R4 exact replay/oracles сохранили прежние SHA-256.
Initial validation.log содержит compile error нового generic test assertion;
assertion исправлен, последующие builds PASS. Финальная проверка после explicit
nonzero guard overlay не ослабляет membership invariant для sentinel0.

Шесть новых tests (часть содержит несколько scenarios) проверяют:

- Все historical request kinds New/Replace/Cancel остаются deduplicated после
  terminal state; использованные IDs после cancel/full fill не переиспользуются.
  Request namespace по-прежнему participant-scoped. Failed requests/IDs можно retry.
- New **и crossing Replace** сначала исполняют первый price level, затем получают
  checked Pro-Rata multiply overflow на втором. Live book, оба sets, все4counters
  и outbox остаются прежними. Retry использует тот же request/ID; последующие
  MatchResult/events/trades/priority сравниваются с control engine без отказа.
- Level aggregate overflow при New не расходует ID/request/counters; retry проходит.
- Stateless allocation policy после первого fill бросает exception или возвращает
  неверный plan на втором уровне. Это также не публикует history/events/state.
- Test-only reflection устанавливает nextBatch=Long.MAX_VALUE: отказ происходит
  **после matching и verify**, до history publication. Оба sets/counters/outbox прежние;
  после восстановления counter retry даёт exact control events. Production counters
  и данные performance runs reflection-записями не менялись.
- Full bounded outbox и failed/partial publication сохраняют прежний batch и блокируют
  команды. Retry sink получает тот же immutable MatchResult instance; ранее blocked
  request после successful drain остаётся доступным.

Observation tests копируют оба history sets и counters до отказа, поэтому обнаружили
бы утечку через shared mutable reference, даже если она не меняет active snapshot.
assertInvariants сохраняется, live pendingNewId проверяется равным0. Control engine
показывает equivalence failed-attempt/no-failed-attempt; отдельные frozen A/B authority
checksums и прежние system golden hashes сравнивают с actual before implementation.

## W2 результаты без instrumentation

| Пара | Before µs/event | After µs/event | Снижение времени | Before B/event | After B/event | Снижение allocations |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 245,67 | 198,40 | 19,24% | 217534 | 94239 | 56,68% |
| 1 | 242,86 | 206,65 | 14,91% | 217752 | 96669 | 55,61% |
| 2 | 276,01 | 259,54 | 5,97% | 218115 | 94471 | 56,69% |
| Median fork medians | 245,67 | 206,65 | ≈15,88% | 217752 | 94471 | ≈56,61% |

Average cost = measured loop+drain /2048 source events, не стоимость всего batch
и не histogram mean. Median batch elapsed503,13 → 423,21ms. Timing выигрыш есть
во всех3парах, но разброс after198–260µs заметен. Точный процент не переносится
на другую history/workload/transport; результаты прежних серий не суммируются.
B/event — trading-owner allocated bytes/source count, не retained heap.

Medians девяти late windows/trace percentiles на вариант:

| Метрика | Before | After |
|---|---:|---:|
| Первые256events, µs/event | 106,51 | 99,79 |
| Последние256events+drain, µs/event | 340,23 | 247,16 |
| Первое окно, B/event | 84371 | 46075 |
| Последнее окно, B/event | 347925 | 142293 |
| fullCycle p99, µs | 687,10 | 600,06 |
| scheduledFullCycle p99, ms | 341,05 | 216,27 |

Это window/percentile medians, не pooled histogram и не medians fork medians
основной таблицы. Window cost содержит boundary overhead, последний — drain.
Хотя первое окно около100µs/event, остальной trace растёт и target не выполнен.
fullCycle не включает начальную lateness; scheduledFullCycle включает и всё ещё
на сотнях ms. Стабильные10000events/s и steady state этим опытом не доказаны.

48valid traces×2048 sent/completed/fills,0rejected/notSent/dropped/outstanding/
queued-at-end. Проверены48authority binaries,727frozen manifest entries и точное
равенство window elapsed/allocation sums whole phase. Прежний authority SHA-256:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.

## Проверка history hotspot

| Prepared history | Before State.copy B | After State.copy B |
|---:|---:|---:|
| 0 | 2304 | 1864 |
| 256 | 26784 | 1864 |
| 512 | 51392 | 1864 |
| 1024 | 100576 | 1864 |
| 2048 | 198912 | 1864 |
| 4096 | 395552 | 1864 |
| 8192 | 788800 | 1864 |

Это exclusive method allocation medians3fresh repeats в отдельной diagnostic JVM
на вариант. Removed при8192 **786936B**. Constant copy cost относится к fixed active
book2, не к произвольной книге. Whole diagnostic cycle при8192:1255712 → 468832B.
Small differences между whole-cycle delta и method delta связаны с другими allocations/
JIT и независимыми medians, не с удалением событий. Agent wall timing не используется
как основной speedup или точная production CPU доля.

42diagnostic authority binaries проверены, SHA одинаков дляsameN before/after.
Все14size counters соответствуют N→N+1: usedIds/requests по-прежнему N+2 before,
а не обнулены; activebook2. History retention не уменьшалась, проверки не отключались.
В after диагностике при8192 ledger.copy по-прежнему393456B, reservePreparedNew168B,
reconciliationRequired11calls +validateCommand1. Следующие hotspots не затронуты.

Критерий correctness/dedup/late-failure atomicity/allocations выполнен. Следующий
P1 — StrategyLedger transaction delta с сохранением markout lifetime, затем readiness.

## Воспроизведение

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# Реализация/проверки after, затем capture --variant after.
# --kind timing --fork0..2, порядок before/after,after/before,before/after:
python docs/experiments/trading-system/matching-history-step13/run.py --output <NEW-RUN-DIR> --variant before --kind timing --fork 0
python docs/experiments/trading-system/matching-history-step13/analyze.py <NEW-RUN-DIR>
# Исправленный HistoryGrowth agent скопировать в <NEW-RUN-DIR>/history-agent.jar:
python docs/experiments/trading-system/matching-history-step13/history.py --output <NEW-RUN-DIR> --variant before
python docs/experiments/trading-system/matching-history-step13/history.py --output <NEW-RUN-DIR> --variant after
python docs/experiments/trading-system/matching-history-step13/history-analyze.py <NEW-RUN-DIR>
```

Before main sources побайтово равны after шага12; единственный изменённый main file
в этом A/B — MatchingEngine.java. Все performance sources одинаковы между variants.
Exact commands/exit/stdout сохранены, agent source/classes/jar/hash также. Test и
другие CPU benchmark loads одновременно не запускались; preflight Java CPU check
не гарантирует отсутствие OS noise. Short traces, field-size reflection reads,
programmatic clock0 в history controls и agent overhead имеют прежние ограничения.

Данные: [comparison](comparison.json), [traces](summary.csv), [forks](forks.csv),
[windows/tails](windows-and-tails.csv), [history](history-comparison.csv),
[hotspot summary](history-comparison.json).

Raw/frozen directories не перезаписывать. Новый эксперимент — новый run directory.
