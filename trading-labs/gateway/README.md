# LLT-022.2 — Order Gateway Control & Fail-Closed Operations

Отдельный `GatewayControl` поверх LLT-022.1. Risk accounting, OwnOrder tracker/journal
и FIX/OUCH adapters сохранены. В Risk Manager добавлены только integration APIs:
safe release RESERVED token, readonly lifecycle queries и one-time final dispatch guard.
Реализацию и tests создал Codex по прямому запросу; не самостоятельная работа учащегося.

```powershell
.\gradlew.bat :trading-labs:testGatewayControl
.\gradlew.bat :trading-labs:testRisk :trading-labs:testFix :trading-labs:testOuch
.\gradlew.bat clean build
```

`gatewayLab/gatewayTest` — isolated source sets, runtime JDK21 + existing riskLab/fixLab
output, JUnit Jupiter для tests. `testGatewayControl` входит в check/build. Новых runtime
dependencies, sockets, worker threads, JMH или load tests нет.

## State machine

| State | Допуск |
|---|---|
| ACTIVE | обычные commands проходят control/risk checks и общий rate budget |
| HALTED | новые risk-increasing commands блокируются; mitigation остаётся возможной |
| CANCELLING | kill latched, известные orders отменяются или остаются под наблюдением |
| RECONCILING | commands блокируются до authority и отдельного authorized reset |

`activateKillSwitch` защёлкивает risk kill и ставит targets на известные orders.
Все unsent ordinary queue entries удаляются с `releaseIfSafe`; SENT/UNKNOWN reserves
сохраняются. Успех cancel request означает лишь отправку. Только confirmed reports
меняют quantities через прежний risk/tracker path. Full fills, partial fills, rejected
и canceled orders продолжают учитываться; duplicate reports подавляет прежний tracker.

Когда все targets подтверждённо terminal и pending очищен, CANCELLING переходит в
HALTED. Полностью успешная массовая отмена **не** включает ACTIVE. Reconnect, refill,
deadline expiry и течение времени тоже не являются разрешением resume.
`GatewayStatus.tradingReady` — aggregate control readiness: ACTIVE, connected, reconciled
и ready risk state. `RiskSnapshot.tradingReady` остаётся исходным market-data input.

## Общая сериализация и фактическая отправка

Выбрана разрешённая заданием синхронизация: все control operations используют
`synchronized(risk)`, тот же monitor, что LLT-022.1. Отдельного lock order нет.
Evaluate, risk reservation, очереди, kill и actual guarded dispatch сериализованы.
`evaluate` — advisory check без token/reservation side effects; он не выдаёт разрешение
на последующую unlocked отправку.

Risk Manager однократно связывается с control dispatch guard. Перед реальным вызовом
gateway guard проверяет private permit текущего dispatch, deadline и актуальный admission.
Прямой `risk.submit()` после подключения control не может обойти state/rate/queue policy;
такой token подтверждённо не отправлен. Второй control owner на тот же risk запрещён.

Kill linearization point — `risk.killSwitch(true)` под общим lock. Пока command проходит
последнюю проверку и gateway submit, kill не может вклиниться между ними. Уже in-progress
dispatch линеаризуется до следующего kill. Последующие и queued New проверяются после kill
и не отправляются. Unlock happens-before следующего lock:
[JLS21 §17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
Детерминированный latch test удерживает dispatch, запускает concurrent kill, затем проверяет
отсутствие отправок New после его linearization. Это аргумент mutual exclusion плюс test
свидетельство, не утверждение, что stress testing доказывает все executions.

Gateway остаётся коротким synchronous mock под этим lock. Mutating gateway callbacks
запрещены прежним risk contract. Blocking transport/event loop будут отдельным этапом;
они здесь не внедряются. Уже начатая отправка не объявляется never-sent из-за нового kill.

## Token Bucket и bounded queue

Default capacity5, refill10tokens/s, cost1 на dispatch attempt. Clock — injected nonnegative
monotonic nanoseconds, в tests AtomicLong. Один token хранится как10^9 integer units,
refill добавляет elapsedNanos×rate, сохраняя fractions. Перед умножением проверяется
время заполнения: long idle saturates на capacity без overflow. `double` не используется.
Отрицательный/backward clock отвергается; clock failure при drain блокирует control.

Один bucket моделирует общий внешний message budget для всех отправляемых здесь commands.
Cancel не получает безлимитного bypass. При нуле tokens emergency cancels ждут refill;
они проходят раньше ordinary New/Replace. Budget консервативно расходуется на dispatch
attempt, включая local-not-sent; возврата tokens после ошибки нет. Kill/reconciliation/reset
никогда не восстанавливают rate budget искусственно. Это учебные параметры, не заявление
о Nasdaq venue limits. Future session messages/retransmits тоже потребуют общего budget.

Ordinary и explicit Cancel queues имеют общий фиксированный capacity конструктора.
Queue full → immediate rejection без risk registration. У принятой queued command уже
есть reservation и original exclusive deadline. Проверки выполняются при enqueue,
dequeue и final dispatch guard, в том числе если deadline истёк во время risk preflight.
Expired/blocked local entries освобождаются только как RESERVED/never-dispatched.
Clock advance сам не вызывает IO: caller вызывает `drain`, также pump работает на
submit/kill/order-event. `status` может обновить bucket credit, но ничего не отправляет.

## Emergency cancel и retry policy

Для incident хранится один target/attempt на root order. Registry ограничен известными
orders; повторный kill не добавляет новые requests для SENT/PENDING/FAILED/UNKNOWN targets.
Client ID создаётся только перед допустимой попыткой, с учётом уже использованных IDs.

- Existing pending Cancel только наблюдается, второй Cancel не создаётся.
- SENT Pending New ждёт Accepted/Rejected; после Accepted можно послать один Cancel.
- Pending Replace сначала разрешается; fills учитываются, proposed reserve сохраняется.
- Confirmed terminal с unresolved pending остаётся под наблюдением до разрешения/authority.
- NOT_SENT/FAILED не ретраятся автоматически. Явный новый Cancel с новым client ID —
  безопасный retry только когда прежний исход известен и tracker actionable.
- UNKNOWN вызывает disconnect/reconciliation, резерв сохраняется, retry блокируется.

Partial mass-cancel failure не делает remaining orders canceled. Partial `C` также
может оставить order active. Истечение времени не считается confirmation. Новый incident
после authorized reset может создать новые отмены для подтверждённо working orders.

## Reconciliation и reset

Disconnect очищает только local queue, вызывает прежнюю connection notification, защёлкивает
kill и переводит control в RECONCILING. Reconnect меняет transport flag, сохраняя блокировку.
При unknown outcome Risk Manager сохраняет прежний Halt/reconciliation contract: дальнейшее
применение reports может требовать authority; сообщения не подменяются фиктивными rejects.

`beginReconciliation()` выдаёт epoch для текущей попытки. `ReconciliationResult` содержит
epoch, consistency verdict и trusted ordered snapshots. Используется существующий atomic
`risk.reconcile`: согласованы должны быть все orders, затем пересчитан risk state. Invalid
последний snapshot не публикует частичное освобождение. Stale epoch, mismatch и false verdict
сохраняют блокировку; protocol incident после success инвалидирует прежний epoch.
Exact duplicate успешного result не создаёт новых journal entries.

Успешная authority оставляет control в RECONCILING и risk kill latched. Отдельный
`reset(ResetAuthorization)` требует connected/reconciled/ready risk, пустую local queue
и явное разрешение. Authorization — доверенная lab fixture с operator ID, не реализация
authentication/permissions. Известная working order может остаться working после authority;
её обязательство учитывается и оператор явно решает разрешить resume. Неопределённые
orders не разрешают reset. Existing journal и quantities не очищаются при reset.

## Tests и стоимость

29 новых JUnit tests: burst20→5sent/15queued, fractional refill, overflow/backward clock,
bounded queue/deadline, final-boundary expiry, kill/New race, repeated kills/reports,
pending cancels, mass-cancel/fill и partial failures, late Accepted/Rejected, replace race,
UNKNOWN, disconnect/reconnect, три разных lifecycle states в authority, invalid/stale
reconciliation, explicit reset и отсутствие rate/raw-risk bypass.

Bucket O(1); queue/target scans O(Q+N) за pass, плюс existing risk candidate/accounting
cost на каждый reserve/event. Массовые отмены ограничены tokens и actionable orders,
registry/history сохраняются in-memory на lab epoch. Decisions history не bounded/durable;
explicit queues bounded. Status — detached immutable snapshot. Состояние admission,
queue/deadlines и cancel targets не являются durable command store. VM/resource failure
rollback и latency guarantees не заявляются; measurements не проводились.
