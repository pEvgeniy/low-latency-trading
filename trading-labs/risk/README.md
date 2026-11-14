# LLT-022.1 — Pre-Trade Risk & Atomic Exposure Reservation

Функциональная lab на существующих `OwnOrder`, `OrderLifecycleTracker` и
`ExecutionJournal`. Ранее OrderGateway в репозитории отсутствовал: здесь добавлен
минимальный synchronous mock contract. FIX/OUCH codecs не переписывались.
Реализацию и tests создал Codex по прямому запросу, не учащийся самостоятельно.

```powershell
.\gradlew.bat :trading-labs:testRisk
.\gradlew.bat :trading-labs:testFix :trading-labs:testOuch
.\gradlew.bat clean build
```

`riskLab/riskTest` — изолированные source sets, runtime JDK21 + прежний fixLab output,
tests — JUnit Jupiter. `testRisk` входит в check/build; новых dependencies, sockets,
worker loops, JMH или profiling нет.

## Лимиты и единицы

Один manager владеет global/account/instrument budget tree. Одна currency, whole shares.
Money/price — `long` в единицах1/10000:250.50→2505000,30000→300000000.
Risk arithmetic использует checked add/subtract/multiply/abs; overflow не становится
отрицательным резервом. BigDecimal прежних OwnOrder/OrderCommand конвертируется только
на границе, лишние decimals не округляются. `double` не используется.

| Limit на каждом scope | Проверка |
|---|---|
| maxOrderQty | полный New/Replace OrderQty, включая CumQty цепочки |
| maxOrderNotional | полный OrderQty × proposed price |
| maxPosition | worst possible position |
| maxOutstandingNotional | gross remaining liability рабочих и pending orders |

Для каждой cell `(account,symbol)`:

```text
Position   = InitialPosition + sum(BUY CumQty) - sum(SELL CumQty)
WorstLong  = Position + OutstandingBuyQty
WorstShort = Position - OutstandingSellQty
WorstMagnitude = max(abs(WorstLong), abs(WorstShort))
```

BUY/SELL outstanding не вычитаются друг из друга. BUY100 и SELL100 при Position0 дают
диапазон[-100,+100], а не нулевую exposure. На account/instrument/global суммируются
WorstMagnitude независимых cells, без share netting между symbols/accounts: явно
консервативная учебная aggregate policy, не portfolio margin model. Instrument scope
объединяет accounts, account scope — symbols. Maps известных accounts/instruments — allowlist.
Cash/PnL, FX и денежная переоценка уже занятой позиции не моделируются.

Pending New резервирует всю quantity. Position выводится из cumulative tracker state,
а не повторным прибавлением LastQty при каждой notification. Cancel Request сохраняет
remaining reserve; confirmed cancel/reject освобождает соответствующий остаток.

Для pending replace (одна активная версия):

```text
ProposedLeaves  = max(0, proposedTotalQty - currentCumQty)
ReserveQty      = max(currentLeaves, ProposedLeaves)
ReserveNotional = max(currentLeaves * currentPrice, ProposedLeaves * proposedPrice)
```

Это max двух возможных обязательств, не сумма старой/новой версии и не maxQty×maxPrice.
Каждый raced fill пересчитывает обе альтернативы с новым CumQty. Даже FILLED старая
версия сохраняет proposed liability до разрешения pending replace. Если Replace ещё
локальный и full fill пришёл до dispatch, его отправка предотвращается.

## Reservation и gateway

`reserveNew(account, command)`, `reserveReplace(command)`, `reserveCancel(command)`
возвращают RiskDecision с reason/scope и opaque RiskReservation при успехе.
Check+registration tracker command+reservation commit — один monitor transition.
Reject не меняет budget/tracker/journal и не расходует ID; принятые IDs не переиспользуются.

```java
var decision = risk.reserveNew("A", command);
if (decision.approved()) {
    var outcome = risk.submit(decision.reservation().orElseThrow());
}
```

Gateway принимает только identity-checked manager-issued token. Перед transport mock
вызывает `verifyDispatch`: token должен быть SENDING на dispatch thread под risk monitor.
Direct gateway call, чужой token и повторный submit отклоняются. Перед submit повторно
проверяются readiness/kill/freshness и актуальность order state: они могли измениться
после reserve. Snapshot query внутри synchronous gateway допустима, mutating callback — нет.

| Outcome | Переход |
|---|---|
| SENT | резерв сохраняется; это не exchange Ack |
| DEFINITELY_NOT_SENT / typed NotSentException | LocalNotSent в journal снимает только локальную pending liability; executions и старая working version сохраняются |
| UNKNOWN / иной RuntimeException | весь резерв сохраняется; Halt/reconciliation, без фиктивного reject |

Достоверность not-sent — trust boundary gateway: требуется доказательство, что command
не попал в transport. IDs остаются занятыми после not-sent. Mock attempts означают
вызовы gateway, не реальный сетевой delivery. VM/resource failures исключены из rollback guarantees.

## Readiness и восстановление

New и увеличивающий qty/notional Replace требуют global tradingReady, connected/reconciled
tracker, выключенный kill switch и свежую ready quote. Clock/receivedNanos — nonnegative
monotonic fixture ticks; age в[0,maxMarketAgeNanos]. Price band:
`[max(1,bid-collar),ask+collar]`, в fixed-point units.
Cancel и Replace, не увеличивающий ни qty, ни notional, разрешены без fresh quote
и под kill switch. Quantity/notional/portfolio limits по-прежнему проверяются для Replace.
Mismatch, disconnect и Halt блокируют все новые commands по conservative tracker policy.

Manager владеет private tracker, наружу выдаёт только immutable views/journal.
`onEvent` принимает normalized FIX/native reports и connection/Halt; прямые commands,
LocalNotSent, authority и Resume в обход специализированных APIs запрещены. Весь event
применяется к `tracker.copy()`, risk accounting проверяется до commit. Invalid event,
conflict или overflow сохраняет last valid quantities/reserve и блокирует новые commands.

`onOrderStateChanged` — audit, не альтернативный writer. Exact current и известные
historical duplicate snapshots ничего не меняют. Неизвестный snapshot означает mismatch,
а не разрешение освободить риск. `reconcile(List<Reconciliation>)` — явно доверенная
ordered authority: все orders должны быть согласованы, connection восстановлен.
Ошибка последнего snapshot откатывает весь batch. После успеха Resume снимает uncertainty,
unsent/unknown tokens больше не отправляются; следующие commands заново проходят limits/gates.
Неизвестная внешняя order без manager/account binding требует отдельного bootstrap.

## Конкурентность, replay, стоимость

Все reads/writes, private tracker, check+reserve и dispatch защищены одним monitor.
Linearization point — публикация validated candidate под lock. Unlock первого потока
happens-before последующего lock другого: [JLS21 §17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
Поэтому следующий reserve видит предыдущий pending obligation. Двухпоточный latch test
подтверждает отсутствие oversubscription; доказательство mutual exclusion опирается на
lock ownership, а не только на результаты test. Shared budget принадлежит одному instance.

Dispatch также держит monitor: gateway здесь короткий deterministic mock, не blocking
TCP IO. Уже начатый dispatch линеаризуется перед последующим kill-switch update.
Изменение policy не объявляет отправленную команду никогда не отправленной.

ExecutionJournal сохраняет commands, unique reports, LocalNotSent и authority decisions;
existing replay восстанавливает business state и execution dedup. Accounting выводится из
этого state плюс initial positions/account registry. Limits/quotes/bindings и gateway/token
outcomes не являются durable risk journal: process-restart store/recovery отложен.

Candidate tracker copy O(N+R+E+J), recomputation O(N+A+I), detached snapshot O(N+A+I+R):
N orders, R requests, E reports, J journal entries, A accounts, I instruments. Map copies,
temporary allocations и epoch history — correctness baseline, без bounded-memory или
latency обещаний. Все monetary calculations checked; performance не измерялся.

36 risk tests: core60/0 scenario, все limits/scopes, BUY/SELL boundaries, SELL fills,
replace/fill/price race и full fill, send outcomes/gates, native partial C, duplicates,
mismatch/atomic authority batch, overflow и конкурентный shared-budget reserve.

LLT-022.2: отдельный [GatewayControl](../gateway/README.md) использует этот же monitor.
Добавлены только safe `releaseIfSafe` для RESERVED tokens, readonly lifecycle bridges
и optional one-time `installDispatchGuard`. После установки guard raw risk submit
не обходит control admission. Candidate accounting и исходные36 tests сохранены.
