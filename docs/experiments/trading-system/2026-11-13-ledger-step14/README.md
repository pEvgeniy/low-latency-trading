# Шаг 14: prepared StrategyLedger fill без history copy

Warmed W2 A/B: **241,51 → 206,48 µs/event**, **94143 → 26689 B/event** по medians
independent fork medians. Normal ledger.copy **1 → 0**; при history8192 whole cycle
**468776 → 26056B**. Correctness/markouts сохранены. CPU growth не устранён:
timing шумный, last window after в этой серии дороже before; target не достигнут.

## Гипотеза и критерий

После matching patch normal fill всё ещё вызывает ledger.copy: clones fills map
и awaitingMarkout list, затем fill может расширить только что скопированный list.
Гипотеза: подготовка immutable totals до risk и commit одного history entry после
success уберёт growing allocations без изменения dedup/cash/markout semantics.

Критерий: все прежние checksums/replay, risk-failure atomicity, duplicates и recovery
сохраняются; pending markouts не удаляются раньше следующего market; ledger.copy0
в normal W2 cycle, O(1)/amortized delta вместо history copy, снижение allocations
во всех3A/B парах. Любое изменение cash/position/negativeMarkouts — отказ от patch.
Timing рассматривается отдельно, без обещания заданного speedup.

## Изменение

Ledger хранит immutable Totals(cash,position,mid,buy,sell,negative). prepareFill
проверяет dedup и прежнюю checked arithmetic в прежнем порядке, готовит Totals и
owner-bound PreparedFill. Никакие live histories/scalars не меняются; null означает
exact duplicate. PreparedFill содержит immutable before reference для проверки
freshness, без нового overflow-prone sequence counter.

QuoteManager вызывает gateway.onEvent и проверяет applied/итоговую inventory
position до commitFill. Commit проверяет owner/before identity, добавляет один fill
в dedup history и awaitingMarkout, затем публикует Totals. Maps/list private to
single-owner ledger, обычных fallible calculations/callbacks после проверки нет;
VM allocation failures исключены из прежнего контракта. HashMap/ArrayList resize
по-прежнему возможен; expected/amortizedO(1) не означает fixed allocation каждого fill.

Arithmetic failure до gateway или risk rejection после preparation не публикуют
ledger. Если risk уже принял event, но возник mismatch позиции, прежнее fail-closed
halt поведение сохранено; новый cross-component rollback успешного risk не вводится.
Single-owner QuoteManager/ledger контракт прежний; дополнительной concurrency
гарантии или отдельного monitor не добавлено. Public StrategySnapshot immutable.

Pending markouts сохраняются **все** до следующего successful onMarket, где
вычисляются прежние adverse comparisons и только затем очищается candidate list.
Ни expiry/pruning, ни раннего clear, ни суммирования markouts по quantity не добавлено.
Duplicate fill после mark не добавляется в pending снова; fills dedup map хранится
по-прежнему. Срок жизни истории/retained heap не ограничен этим patch.

Market/reconciliation пути **сохраняют isolated ledger.copy**: maps/list detached,
immutable Totals можно разделять. fill() для recovery использует тот же prepare/
commit; market() сначала рассчитывает все результаты, затем меняет list/totals.
onMarket всё ещё O(history copy+pending markouts), recovery — batch candidate path.
Об улучшении W3/market path performance здесь не заявляется. Readiness scans не менялись.

## Эксперимент

Frozen before/after classes/sources с SHA-256. Before содержит matching/bindings
patches одинаковые after; main diff только StrategyLedger.java и QuoteManager.java.
W2 DIRECT CAPACITY rate10000,count2048,warmup256,capacity1024,seed2402,FIFO,
scalar telemetry/windows256. Три независимые JVM пары A/B,B/A,A/B;5disposable
prewarm traces+3late repeats/fork, fresh business state. Heap256m–768m,
без agent/JFR/transaction timers/JIT flag changes. Median3late/fork, потом median3fork.

Отдельный corrected HistoryGrowth agent: N0..8192,3fresh fixtures/size/variant,
по1New→fill cycle N→N+1, activebook2. Setup/checker/replay вне timer. Все14history
sizes, включая fills/awaitingMarkout=N→N+1, проверяются. Agent timing не смешивается
с основным A/B. Raw/frozen paths не перезаписывать; новый опыт — новый run directory.

## Correctness

`validation.log`: system build/preparePerformance/simulationDemo/verifyIsolation PASS.
**108test executions**, failures/errors/skipped0; XML в tests/, totals в verification.json.
R1–R4 exact replay/oracles сохранили прежние SHA-256. Восемь новых tests проверяют:

- Preparation/discard/duplicate не публикуют history; conflict/foreign/stale plans
  отклоняются. Fill и market меняют immutable Totals identity. Copy независим.
- 1200mixed BUY/SELL fills, duplicates и market updates сравниваются после каждого
  шага с independent BigInteger cash/position/MTM/quantities и отдельным pending list.
-64pending markouts с qty3 живут до next market, считаются по events, не quantity;
  fork, повторные market/duplicate deliveries не дают потери/double count.
- Late MTM overflow до fill commit не расходует event ID; market overflow не меняет
  snapshot/pending. Retry тем же ID проходит при представимой arithmetic.
- Integration: risk overfill reject после ledger preparation оставляет ledger/pending
  и risk CumQty прежними, сохраняя recovery Halt. Conflicting duplicate также
  сохраняет ledger и включает прежний fail-closed gateway behaviour.
- Integration: fractional-price arithmetic failure происходит до risk event,
  не публикует fill/markout; risk CumQty0 и gateway kill как прежде.
- Failed recovery authority не публикует candidate; valid/repeated recovery и
  повтор recovered fill дают один cash update и один markout на следующем market.

Constant-size immutable preparation добавляет небольшой bounded allocation;
zero-allocation claim нет. Market/recovery full copies сохраняются, W3 speedup не заявлен.

## Основной W2 A/B

| Пара | Before µs/event | After µs/event | Time reduction | Before B/event | After B/event | Allocation reduction |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 241,51 | 236,19 | 2,21% | 94500 | 26689 | 71,76% |
| 1 | 280,54 | 192,49 | 31,39% | 94143 | 25150 | 73,29% |
| 2 | 230,12 | 206,48 | 10,27% | 94039 | 27902 | 70,33% |
| Median fork medians | 241,51 | 206,48 | ≈14,50% | 94143 | 26689 | ≈71,65% |

Average = measured loop+drain elapsed /2048source events, не время всего batch
и не mean histogram. Median batch494,62 → 422,88ms. B/event — exact trading-owner
allocated bytes/source count, не retained heap. Предыдущие≈207µs после matching
и нынешние≈206µs — разные series; baseline этого A/B≈242µs. Их нельзя напрямую
сравнивать или суммировать проценты разных этапов. Все пары быстрее, но timing
gain2–31% и after192–236µs показывают существенный noise/JVM sensitivity.

Medians девяти late windows/trace percentiles на вариант:

| Метрика | Before | After |
|---|---:|---:|
| Первые256events, µs/event | 99,81 | 99,76 |
| Последние256events+drain, µs/event | 242,08 | 344,91 |
| Первое окно, B/event | 45728 | 32228 |
| Последнее окно, B/event | 141965 | 25062 |
| fullCycle p99, µs | 812,03 | 502,02 |
| scheduledFullCycle p99, ms | 283,12 | 219,41 |

Это window/percentile medians, не pooled histogram или medians fork medians основной
таблицы. Windows содержат boundary overhead, последнее — drain. Last-window wall
after **хуже** before; причина сдвига отдельно не установлена. Readiness scans —
известная O(N) работа, но не доказанная причина разницы variants: сам readiness code
здесь одинаковый. Поэтому CPU/history degradation не объявляется устранённой.
Первые≈100µs могут включать offered schedule pacing10k/s и не доказывают headroom.
fullCycle исключает начальную lateness, scheduledFullCycle включает её и остаётся
на сотнях ms. Goal sustained10k/<100µs/<1ms не достигнут, steady state не доказан.

48valid W2 traces:2048sent/completed/fills,0rejected/notSent/dropped/outstanding/
queued-at-end. Проверены48authority binaries,732frozen manifest entries иwindow
elapsed/allocation sums=whole phase. Прежний authority SHA-256:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.

## Проверка history hotspot

| History | Before cycle B | After cycle B | Before ledger.copy B | After copy calls |
|---:|---:|---:|---:|---:|
| 0 | 27112 | 26856 | 160 | 0 |
| 256 | 40216 | 26040 | 12528 | 0 |
| 512 | 54056 | 26056 | 24816 | 0 |
| 1024 | 81704 | 26056 | 49392 | 0 |
| 2048 | 137000 | 26056 | 98544 | 0 |
| 4096 | 247592 | 26056 | 196848 | 0 |
| 8192 | 468776 | 26056 | 393456 | 0 |

Отдельные diagnostic JVM,3fresh repeats/size/variant, method/whole allocation medians.
При8192 before copy393456B +fill update49304B (включая рост скопированного ArrayList).
After prepareFill160B +commitFill32B =192B. Whole cycle removed442720B; whole/method
medians могут немного отличаться из-за small allocations/JIT. Agent меняет inlining/
escape analysis: его wall/bytes не смешиваются с основным uninstrumented A/B.

42diagnostic authority binaries совпадают дляsameN before/after;14sizes проверены:
fills/awaitingMarkout=N→N+1, activebook2. Pending markouts/history не удалялись.
HashMap/ArrayList resize между выбранными N остаётся возможен; нет утверждения
о fixed worst-case allocations каждого fill или bounded heap. При8192 остаются
11reconciliationRequired calls и1validateCommand scan. Критерий correctness/markouts/
allocations выполнен. Следующий отдельный P1 — readiness/unresolved transitions.

## Воспроизведение

```powershell
.\gradlew.bat :trading-system:build :trading-system:preparePerformance :trading-system:simulationDemo
python docs/experiments/trading-system/snapshot-step2/run.py capture --output <NEW-RUN-DIR> --variant before
# Реализация/проверки after, затем capture --variant after.
# --kind timing --fork0..2, порядок A/B,B/A,A/B:
python docs/experiments/trading-system/ledger-step14/run.py --output <NEW-RUN-DIR> --variant before --kind timing --fork 0
python docs/experiments/trading-system/ledger-step14/analyze.py <NEW-RUN-DIR>
# Corrected HistoryGrowth agent в <NEW-RUN-DIR>/history-agent.jar:
python docs/experiments/trading-system/ledger-step14/history.py --output <NEW-RUN-DIR> --variant before
python docs/experiments/trading-system/ledger-step14/history.py --output <NEW-RUN-DIR> --variant after
python docs/experiments/trading-system/ledger-step14/history-analyze.py <NEW-RUN-DIR>
```

Before main sources равны aftermatching-step13, main diff ровно StrategyLedger/
QuoteManager, performance sources одинаковы. Exact commands/exit/stdout иagent/
sources/classes/manifests сохранены. Другие tests/CPU benchmark loads одновременно
не запускались. Java CPU preflight не исключает OS noise. History controls clock0
и unpaced; основной W2 — прежний scheduled trace. Unused scalar control results
сохраняют прежнее ограничение интерпретации standalone timing; оно не влияет на
основную таблицу, observable command cycle и object-valued snapshot controls.

Данные: [comparison](comparison.json), [traces](summary.csv), [forks](forks.csv),
[windows/tails](windows-and-tails.csv), [history](history-comparison.csv),
[hotspot summary](history-comparison.json).
