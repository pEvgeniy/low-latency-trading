# LLT-023.1 — Single-Threaded FIFO Matching Engine

Отдельная учебная matching book в `org.hft.experiments.matching`. Существующий
`org.hft.orderbook.OrderBook` реконструирует public market data и не выполняет matching.
Его исходники и правила LLT-001 не менялись. Реализация создана Codex по прямому запросу;
не считать самостоятельной работой учащегося.

```powershell
.\gradlew.bat :trading-labs:testMatching
```

## Контракт

- Один symbol на engine, один owner thread для всех операций, включая чтение и adapters.
  Внутренней синхронизации нет; одновременный доступ не поддерживается. Передача immutable
  результатов другому потоку требует внешней безопасной публикации.
- Только BUY/SELL limit DAY, положительные `long` price ticks и quantities. DAY означает
  срок жизни текущего учебного epoch; таймер закрытия дня и session lifecycle не реализованы.
- `submit(NewOrder)`, `cancel(CancelOrder)`, `replace(ReplaceOrder)`, `snapshot()`.
  `apply` — общий вход для deterministic command replay.
- Order ID глобально уникален за engine epoch, даже после исполнения/отмены. Replace
  сохраняет order ID. Client request ID уникален в пределах participant за epoch;
  root request ID New сохраняется для own-order chain. Неуспешная команда IDs не потребляет.
- Replace задаёт **total OrderQty с уже исполненным CumQty**. Total должен быть больше
  CumQty; для полного снятия используется Cancel. Owner проверяется для Cancel/Replace.
- Лучшая цена, затем FIFO. Сделка всегда по цене resting order. Partial fill и уменьшение
  total без изменения цены сохраняют priority; увеличение total или смена цены дают новый
  priority. No-op Replace сохраняет priority. Repriced order сразу может исполниться.
- После каждой операции обе непустые стороны удовлетворяют `BestBid < BestAsk`.
  Active `total = cum + remaining`, remaining положителен; terminal snapshots допускают
  нулевой remaining. Cancel сохраняет total/CumQty и обнуляет remaining.

Индекс `orderId -> Node` ведёт прямо к узлу intrusive doubly linked FIFO. Удаление
произвольного узла не сканирует уровень. Цены — TreeMap, индекс — HashMap.
Snapshots/results immutable и не выдают mutable nodes наружу.

Это выбранный учебный контракт. Основа price/time priority описана в
[Nasdaq market model](https://www.nasdaqtrader.com/trader.aspx?id=TradingUSEquities);
правила потери FIFO при изменении цены/увеличении количества — в
[CME FIFO](https://cmegroupclientsite.atlassian.net/wiki/spaces/EPICSANDBOX/pages/457218521).
Политики отдельных площадок могут отличаться; hidden liquidity, STP и routing отсутствуют.

## События и независимые adapters

Успешная команда возвращает один immutable `MatchResult`: batch ID, исходная команда,
финальное состояние affected order и ordered events. Все счётчики начинаются с 1:
batch/event/trade IDs и logical priority детерминированы, wall clock не участвует.

New: `Accepted -> Traded* -> Rested?`. Replace: `Replaced -> Traded* -> Rested?`
при потере priority; сохраняющий priority Replace выдаёт только `Replaced`.
Cancel выдаёт `Canceled`. `Traded` содержит одну сделку и оба post-fill состояния;
у обоих участников увеличивается CumQty на одинаковое количество.

`MarketDataOutputAdapter` переводит события в существующие BookEvent и применяет их
к отдельному OrderBook: остаток становится Add, maker fill — Execute, Cancel — Delete.
Уменьшение без потери FIFO — CancelPartial; потеря priority — Delete, затем eventual Add
с тем же ID. Старый BookEvent.Replace здесь не используется, поскольку его контракт другой.
Агрессор до появления resting residual не становится public liquidity.

`OwnOrderOutputAdapter` выбирает participant и использует существующие
OrderLifecycleTracker/OwnOrder/ExecutionJournal из FIX lab. New/Cancel/Replace command
регистрируется непосредственно перед соответствующим подтверждением; это synchronous
внутренний simulator, без моделирования сетевых pending races. Native incremental fills
и reductions сохраняют общий quantity accounting. Execution ID включает matching event ID
и order ID, поэтому обе стороны self-trade учитываются независимо. Один tick соответствует
одной currency unit этой лабораторной, конвертация в BigDecimal точная.

Каждый adapter должен получать **все batches по порядку с первого**, включая чужих
participants. Gap, symbol mismatch или конфликт payload для прежнего batch ID отклоняются.
Точный duplicate ничего не меняет. Candidate state публикуется целиком после обработки
batch: ошибка последнего события не оставляет предыдущие события частично применёнными.

## Атомарность и публикация

Engine применяет команду к candidate copy и проверяет инварианты до commit. Validation,
неизвестные/повторные IDs, ownership и arithmetic overflow не изменяют состояние,
счётчики или outbox. Rollback при VM/resource failure не обещается.

Успешный commit помещает результат в bounded in-memory outbox (по умолчанию 4096 batches).
При полном outbox новая команда отклоняется до изменения книги. `publishNext(sink)`
передаёт самый старый batch и удаляет его только после успешного возврата sink.
Если sink частично доставил batch и выбросил RuntimeException, batch сохраняется,
`publicationFailed=true`, новые команды блокируются. Повторный publish передаёт тот же
результат: уже обслуженные adapters дедуплицируют его. Блокировка снимается после
успешного опустошения outbox. Callback не может повторно войти в mutation/publication.

Book commit и downstream fan-out не являются одной транзакцией: после сбоя получатели
временно могут отставать. Outbox делает это явным и допускает безопасную повторную
доставку в рамках процесса. Durable recovery и exactly-once transport здесь не заявлены.
Внешний получатель также должен обеспечивать идемпотентность по стабильным IDs.

## Проверки и стоимость

24 tests проверяют обе стороны, resting prices, 30/70/20, FIFO, отмену head/middle/tail,
все варианты Replace, ошибки/overflow, quantity conservation, self-trade accounting,
bounded outbox и partial fan-out retry, adapter gaps/conflicts и atomic failure.
Поток 2753 New/Cancel/Replace выполняется дважды: exact state/events/IDs/journals/L3/FIFO/L2
совпадают. Дополнительно 1500 seeded команд сверяются после каждого шага с независимой
моделью: несортированный список, линейный выбор лучшего maker, без production helpers.
Own execution journals также воспроизводятся через существующий replay.

Внутри candidate удаление известного узла O(1), удаление пустого уровня O(log P),
поиск лучшего уровня TreeMap O(log P); K сделок требуют O(K log P) в верхней оценке.
Однако вся public операция включает copy/проверку: O(N log P + H + K log P), где N —
активные заявки, H — история принятых order/request IDs. Поэтому public Cancel не O(1).
Full snapshot — O(N + P). MD adapter копирует текущую книгу; own adapter копирует tracker
и journal. Histories IDs, batches и journals хранятся весь epoch и не bounded;
bounded только pending outbox. Это читаемый correctness baseline без latency claims.
Новых JMH, sockets, ITCH/OUCH codecs, risk rules и gateway bypass нет.
