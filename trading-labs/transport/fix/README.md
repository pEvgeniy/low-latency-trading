# LLT-021.1 — FIX 4.4 Order Lifecycle Simulator

Функциональная лабораторная собственных заявок: Strategy Simulator → logical FIX
adapter → independent Mock Exchange → Order Lifecycle Tracker → Execution Journal.
Исходники созданы Codex по прямому запросу; это не самостоятельная работа учащегося.

```powershell
.\gradlew.bat :trading-labs:testFix
.\gradlew.bat :trading-labs:fixLifecycleDemo
.\gradlew.bat clean build
```

`fixLab/fixTest` — изолированные source sets существующего `trading-labs`, по аналогии
с ITCH lab. Runtime только JDK21; test dependency — существующий JUnit Jupiter.
`testFix` входит в `check/build`. Зависимостей на public L3 book, Agrona, Aeron или
QuickFIX/J нет. Нового Gradle-модуля ради небольшого simulator не требуется.
OUCH codec находится в [следующей lab](../ouch/README.md), которая использует этот же
OwnOrder/tracker/journal. FIX TCP session, persistence/resend и reconnect engine сюда не входят.
JMH, measurements, реальные биржевые подключения и threads не добавлены.

## Источники и профиль лабораторной

Проверено 11 ноября 2026:

- [QuickFIX/J FIX44 dictionary](https://raw.githubusercontent.com/quickfix-j/quickfixj/master/quickfixj-messages/quickfixj-messages-fix44/src/main/resources/FIX44.xml):
  FIX 4.4 message/tag/enum definitions. Это reference, библиотека не подключается.
- [FIX Trading Community: Order State Changes, EP284](https://www.fixtrading.org/wp-content/uploads/download-manager-files/FIX-Latest-as-of-EP284-Order-State-Changes.pdf):
  B.1.b/c — cancel/fill, C.1/C.3 — replace/fill, state precedence. Документ — FIX Latest;
  для FIX4.4 codes отдельно использован dictionary выше.
- [FIX Trading Community: Trade specification](https://cdnws.fixtrading.org/wp-content/uploads/download-manager-files/Trade-COMPLETE.pdf):
  ExecutionReport и сохранение cumulative accounting при замене.

Это явное подмножество application semantics: limit orders, целые shares в signed
`long`, BUY/SELL, положительная decimal price через `BigDecimal`, один simulated
venue/trading-day namespace на tracker. Decimal scale нормализуется; `double` не используется.
Новые заявки в этом lab сначала получают New Ack либо Rejected; cancel/replace до New Ack,
несколько одновременных модификаций, trade bust/correction, unsolicited cancel/restatement,
fractional quantities и все возможные FIX transitions пока не поддерживаются.
Это ограничения simulator, не запреты FIX. Внешний session engine должен обеспечивать
порядок доставки application events; out-of-order reports не буферизуются.

## Модель и quantity accounting

`OwnOrder` — отдельный immutable snapshot own-order chain, никак не связанный
с публичными ITCH order references, `Order` или `OrderBook`. Root ID постоянен,
`acceptedClOrdId` меняется только после подтверждённой замены. Exchange OrderID
в этом профиле стабилен по всей цепочке. Каждый New/Cancel/Replace имеет глобально
уникальный client request ID на срок жизни tracker, включая отклонённые запросы.
`OrigClOrdID` для следующей модификации — последняя **принятая** версия, не последняя
попытка запроса. Сторона и инструмент модификациями не меняются.

Рабочий status (`NEW`, `PARTIALLY_FILLED`, `FILLED`, `CANCELED`, `REJECTED`, локальный
`PENDING_NEW`) хранится отдельно от pending action. Pending хранит request ID,
original accepted ID, предложенные qty/price и признак exchange acknowledgement.
Отправка Cancel не означает Canceled; отправка Replace не меняет working terms.
`wireStatus` отражает precedence: подтверждённый Pending Cancel/Replace выше состояния
частичного и даже полного исполнения, пока request не разрешён.

| Событие | Результат |
|---|---|
| New Ack (`150=0`) | NEW, OrderQty/price из New; pending очищен |
| Trade (`150=F`) | CumQty увеличивается ровно на LastQty; текущий accepted ID/старые параметры до Replace Ack |
| Pending Cancel (`150=6`) | pending acknowledged; количество не меняется |
| Canceled (`150=4`) | LeavesQty=0, CumQty сохраняется, canceled remainder=OrderQty−CumQty |
| Pending Replace (`150=E`) | pending acknowledged; working qty/price прежние |
| Replaced (`150=5`) | accepted ID/qty/price обновлены; CumQty всей цепочки сохранён |
| Rejected (`150=8`) | в профиле только отказ New: REJECTED, CumQty=LeavesQty=0 |
| Cancel Reject (`35=9`) | отказ Cancel или Replace, pending очищен, рабочая заявка не становится REJECTED |

Для активной заявки `OrderQty = CumQty + LeavesQty`. Для CANCELED с нулевым LeavesQty
разница — canceled remainder, поэтому равенство из двух слагаемых не навязывается
terminal reports. REJECTED также имеет нулевой LeavesQty. Отрицательные значения,
overfill, самовольные изменения CumQty в non-trade reports и несовпадающие totals
отклоняются до commit. У OwnOrder `lastQty/lastPx` — последнее принятое исполнение;
у non-trade ExecutionReport они равны нулю или отсутствуют.

Replace quantity означает **полный новый OrderQty**, включая уже исполненный CumQty.
Пример: qty100/cum60 → Replace qty150 даёт leaves90. Если raced CumQty стал выше
запрошенного уменьшения, подтверждение использует `max(requestedQty, CumQty)` и leaves0,
как stop-executing case C.3.b/c; отрицательного остатка нет. Если вся старая заявка уже
исполнилась, mock отвечает Cancel Reject (too late), не оживляет её увеличением qty.
`Replaced` — причина report (ExecType); рабочий OrdStatus после него — NEW/PARTIALLY_FILLED/FILLED.

## Adapter, mock и journal

`Fix44Adapter` разбирает strict synthetic `tag=value|` bodies или SOH-delimited bodies.
Это **не полный wire FIX message**: session header, BeginString, BodyLength, CheckSum,
MsgSeqNum, SendingTime и обязательный полный набор полей настоящего FIX не реализованы.
AvgPx/fees/currency и instrument components тоже вне выбранного logical subset.
Поддержаны request35=D/F/G и report35=8/9; unknown tags/codes, duplicate tags,
missing fields, fractional shares, numeric overflow и mixed delimiters отклоняются.

Основные поля: 11/41 client chain IDs,37 OrderID,17 ExecID,150 ExecType,39 OrdStatus,
55 symbol,54 side,38 OrderQty,14 CumQty,151 LeavesQty,44 limit price,32 LastQty,31 LastPx;
для CancelReject — 434 CxlRejResponseTo и102 CxlRejReason. PossDupFlag43 допускается,
но не управляет учётом: любой повтор execution определяется по ExecID, даже без43=Y.

`MockExchange` имеет собственную state machine, независимо от tracker. Tests управляют
порядком `acknowledgeNew`, `acknowledgePending`, `fill`, `complete`, `rejectModification`.
Это scripted exchange, без matching и времени. Independent literal fixtures отдельно
закрепляют FIX4.4 codes/fields и основной сценарий, чтобы общий adapter не скрывал ошибки.

Journal содержит принятые commands, уникальные logical reports, connection notifications
и explicit reconciliation decisions. Exact normalized duplicates не меняют state и не
создают вторую запись. Повтор ExecID с иным смыслом — ошибка, в том числе для другой
заявки. Decimal scale и PossDupFlag не являются смысловыми различиями. Cancel Reject
не имеет ExecID: его dedup key — уникальный ClOrdID отклонённого запроса. Maps/history
хранятся весь lab epoch и не bounded; durable storage и crash consistency не заявляются.
Валидация создаёт immutable candidate до commit order/index/journal. Ошибка оставляет
observable state прежним; rollback после VM/resource failures не гарантируется.

`ExecutionJournal.replay` строит новый tracker из commands и reports, не пытается
восстановить pending requests по одним fills. Повторные report entries также подавляются.
Повторить команды в уже существующем tracker нельзя: unique client IDs остаются занятыми.

## Disconnect и reconciliation

`Connection(false)` — локальное уведомление, без сетевой реализации. Все нетерминальные
заявки и terminal заявки с неразрешённым pending action помечаются `reconciliationRequired`.
Их quantities, status и pending action сохраняются. `Connection(true)` этот флаг не снимает.
Обычные reports могут обновлять учёт, но тоже не снимают uncertainty автоматически.

Пока connection отсутствует или хотя бы одна заявка требует reconciliation, simulator
блокирует **все новые commands**, включая Cancel: консервативная policy лабораторной.
Unknown Order в Cancel Reject также означает uncertainty, не самовольный terminal reject/cancel.

`ExecutionJournal.Reconciliation` — отдельный явно доверенный application snapshot,
не новый FIX message. Caller обязан установить authority и ordered cutoff после всех
пропущенных events и подтвердить отсутствие outstanding requests. В lab это deterministic
fixture; реальный статус-запрос/reconciliation protocol отложен. Только тогда можно
очистить pending/reconciliation. Проверяются известная current/pending replacement version,
OrderID, qty/price, monotonic CumQty и внутренние accounting invariants. Полностью исполненная
известная версия не может стать working. Старые неполученные reports с новыми ExecIDs после
такого cutoff не переупорядочиваются: нарушение accounting отклоняется, а не double-counts.

## Проверки и стоимость

28 JUnit tests: основной сценарий100→40→Cancel→Pending→20→Canceled→Duplicate,
cancel/fill и replace/fill до/после pending ack, full-fill race, decreasing replacement,
New/Cancel/Replace rejection, wrong IDs/status/side/instrument/qty/price, invalid transitions,
literal parsing, ExecID conflicts, unknown-order reconciliation, global command restriction,
disconnect с неподтверждённым Cancel, authoritative working/canceled/replaced outcomes
и deterministic journal replay с injected duplicates. Demo выводит:

```text
status=CANCELED CumQty=60 LeavesQty=0 canceledRemainder=40 duplicateApplied=false
deterministicReplayMatches=true
```

Report lookup/index/dedup — expected O(1) плюс decimal/string comparisons; immutable
candidate имеет фиксированное число полей. Command risk gate и disconnect — O(N) по
заявкам, reconnect — O(1). Parser — O(D) по символам с allocations на fields/BigDecimals;
очень длинные arbitrary numeric inputs не являются performance контрактом. Journal/index
retention O(N+R+E+Djournal), где R — requests, E — уникальные reports. Detached view/journal
копируют O(N)/O(J); replay повторяет исходные transitions, включая O(N) command risk checks.
Все методы требуют одного owner, thread-safety не заявляется; snapshots immutable.
Latency/throughput не измерялись.

LLT-021.2 добавляет native `OrderUpdate` для incremental protocols и explicit journal
`Halt/Resume`. При Halt новые commands/reports блокируются до authority для всех orders
и отдельного Resume. Trusted `Reconciliation.executionCorrection=true` разрешён только
в Halt для восстановления после неподдерживаемого trade bust; ordinary reconciliation
сохраняет прежнюю monotonic CumQty policy. Known pending replacement authority может
подтвердить новый exchange orderRef и improved price. Исходные FIX scenarios сохраняются.

LLT-022.1 добавляет isolated `tracker.copy()` для application transaction candidate
и journal `LocalNotSent`: только доверенное доказательство, что pending command не попал
в transport. Для New это локальный REJECTED, для Cancel/Replace снимается pending при
сохранении working state/fills. Client ID не освобождается. Atomic reservation и gateway
guard находятся в [risk lab](../../risk/README.md), codecs не меняются.
