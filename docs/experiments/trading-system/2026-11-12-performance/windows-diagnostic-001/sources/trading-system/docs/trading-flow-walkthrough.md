# Сквозной сценарий: от рынка до позиции и денег

Начните с [TradingFlowWalkthroughTest](../src/test/java/org/hft/simulation/TradingFlowWalkthroughTest.java).
Это один последовательный JUnit test с реальными компонентами системы. Каждый блок
сначала выполняет события, затем assertions проверяют результат. Production-код не изменён.

Запуск из корня репозитория с JDK 21:

```powershell
.\gradlew.bat :trading-system:tradingWalkthrough --console=plain
# Повторить с выводом, если Gradle сообщает UP-TO-DATE:
.\gradlew.bat :trading-system:tradingWalkthrough --rerun-tasks --console=plain
```

Задача запускает только этот test и печатает checkpoints: время, состояние own orders,
позицию, cash, MTM, BUY/SELL exposure, число биржевых trades и ожидающих событий.
Обычный `:trading-system:test` тоже включает этот сценарий. Конфигурация labs исправлена:
обход через `--configure-on-demand` больше не требуется.

## Сценарий и ожидаемые состояния

Одна акция TEST, account A, FIFO, без faults. Начальная внешняя ликвидность:
bid 9990 / ask 10010. Midpoint 10000, strategy half-spread 2 ticks:
котируем BUY 10@9998 и SELL 10@10002. Обозначение `10@9998` — 10 акций по 9998 ticks.

`t` — logical nanoseconds, не wall-clock и не измеренная latency. Задержки сценария:
команда 3, market data 1, own report 2. `until(s, t)` обрабатывает все события до t
включительно и оставляет более поздние deliveries в очереди.

| t | Что произошло | Клиентская позиция | Cash | BUY/SELL exposure |
|---:|---|---:|---:|---|
| 0 | Exchange создал внешний book; клиент ещё не получил пакеты | 0 | 0 | 0 / 0 |
| 1 | ITCH декодирован, клиент восстановил L3 | 0 | 0 | 0 / 0 |
| 10 | Strategy выбрала quotes; risk зарезервировал объём; команды отправлены | 0 | 0 | 10 / 10 |
| 13 | Matching принял и разместил quotes; клиент ещё видит PENDING_NEW | 0 | 0 | 10 / 10 |
| 14 | Собственные quotes появились в public book; own Ack ещё в пути | 0 | 0 | 10 / 10 |
| 15 | Own Acks перевели обе заявки в NEW | 0 | 0 | 10 / 10 |
| 100 | Внешняя SELL исполнила 4 нашей BUY на exchange | 0 | 0 | 10 / 10 |
| 101 | Public EXECUTE уменьшил клиентский bid с 10 до 6 | 0 | 0 | 10 / 10 |
| 102 | Own fill обновил lifecycle, risk и accounting | +4 | −79984 | 6 / 10 |
| 201 | Внешняя BUY исполнила 4 нашей SELL; public ask уже уменьшился | +4 | −79984 | 6 / 10 |
| 202 | Own SELL fill закрыл позицию | 0 | +32 | 6 / 6 |

Cash и MTM здесь измеряются в **half-tick × share**: покупка стоит `2 × 9998 × 4 = 79984`,
продажа даёт `2 × 10002 × 4 = 80016`. Итог +32 в этих единицах, или +16 tick × share,
при нулевых комиссиях. Это арифметика synthetic fixture, не результат реальной торговли.
В t=102 MTM равен `−79984 + 4 × 20000 = 16`: mark — последний observed midpoint в half-ticks.

В конце остались две живые PARTIALLY_FILLED заявки по 6 акций. Нулевая позиция
не освобождает их exposure: они ещё могут исполниться. Тест заканчивается на этом
согласованном delivery checkpoint; отмена этих остатков в сценарий не входит.

## По каким методам проходит событие

Все ссылки ниже ведут в runtime системы; тест управляет временем и читает состояние.

1. **Внешний рынок.** `TradingSimulation.external` ставит `External` в scheduler.
   `drain → handle → SimulatedExchange.external → MatchingEngine.apply` меняет биржевой
   book и фиксирует matching result/outbox.
2. **Публикация рынка.** `SimulatedExchange.buildPublication → encodeAndArchiveMarketData` использует `MatchingMarketData.events`
   и `SyntheticItch.encode`, создаёт ITCH/MoldUDP64 packets. `publish` ставит deliveries
   в scheduler. `handle(Market) → SimulatedTradingClient.market → ItchSessionReceiver.onFeed`
   выполняет decoding/sequencing и обновляет независимый клиентский L3.
3. **Решение.** `evaluate → SimulatedTradingClient.evaluate` строит L2 по клиентскому book.
   `QuoteManager.onMarket → refreshQuotes → InventoryAwareStrategy.evaluate` вычисляет desired
   quotes из рынка и текущего inventory. Подтверждённые собственные public IDs исключены
   из pricing input: стратегия ориентируется на exogenous liquidity.
4. **Отправка.** `QuoteManager.maintainQuote → submitNewQuote → GatewayControl.submit → PreTradeRiskManager`
   проверяет readiness/лимиты и резервирует exposure. Через `OrderGateway` вызывается
   `TradingSimulation.send`, который ставит `Dispatch` в scheduler. Клиент пока PENDING_NEW.
5. **Приём на exchange.** `handle(Dispatch) → SimulatedExchange.receive → MatchingEngine.apply`.
   Пассивная заявка становится resting order. Result преобразуется отдельно в public
   market data и own ACCEPTED report, у каждого потока своя доставка.
6. **Исполнение.** Внешний aggressor проходит тот же matching path и исполняется по
   resting price. Public EXECUTE меняет L3; own FILL приходит по отдельному пути:
   `handle(Own) → SimulatedTradingClient.own → QuoteManager.onExecution`.
   `GatewayControl.onEvent` обновляет lifecycle/risk; strategy ledger учитывает уникальный
   fill в position/cash. Приход market data сам по себе этого не делает.
7. **Проверка.** На полностью доставленных границах `TradingSimulation.snapshot` вызывает
   `SimulationInvariantChecker`: exact exchange/client L3, lifecycle/risk commitments,
   journal replay и независимый accounting oracle по authoritative executions.

Основные файлы: [TradingSimulation](../src/main/java/org/hft/simulation/TradingSimulation.java),
[client](../src/main/java/org/hft/simulation/SimulatedTradingClient.java),
[exchange](../src/main/java/org/hft/simulation/SimulatedExchange.java),
[QuoteManager](../src/main/java/org/hft/strategy/QuoteManager.java),
[GatewayControl](../src/main/java/org/hft/gateway/GatewayControl.java),
[PreTradeRiskManager](../src/main/java/org/hft/risk/PreTradeRiskManager.java).

После рефакторинга 12 ноября крупные участки разделены по шагам:

| Входной метод | Методы, в которые можно зайти через Step Into |
|---|---|
| `ItchOrderBookAdapter.apply` | Проверка Stock Locate → `applyAdd` / `applyExecution` / `applyCancellation` / `applyDeletion` / `applyReplacement` → `OrderBook.apply` |
| `ItchOrderBookAdapter.fromSnapshot` | Новый candidate → `restoreOrdersFromSnapshot` → сравнение восстановленного snapshot с исходным |
| `ItchSessionReceiver.onFeed` | `decodeConfiguredFeedPacket` → `validatePayloadsAgainstHistory` → `retainBootstrapPacket` или `applyToActiveSession` → `rememberReceivedMessages` |
| `ItchSessionReceiver.installSnapshot` | `validateSnapshotMapping` → `validateSnapshotSequence` → `rebuildSnapshotWithRetainedMessages` (внутри `replayRetainedMessages` и `observeBootstrapHorizon`) → commit active handler |
| `ItchFeedHandler.onPacket` | `decodePacketMessages` → tracker `observe` → `copyAndBufferMessages` → `removeContiguousMessages` → `validateRecoveryCapacity` → `applyContiguousMessagesToCandidate` → tracker `advanceTo` → `commitPacket` |
| `MatchingEngine.applyCommand` | `acceptAndMatch` / `cancelActiveOrder` / `replaceAndMatch`, затем `verify` и `commitMatchingResult` |
| `SimulatedExchange.receive` | `receiveNewOrder` / `receiveCancel` / `receiveReplace` |
| `SimulatedExchange.buildPublication` | `encodeAndArchiveMarketData`, затем `collectOwnReports`; trade обрабатывает `recordTradeAndOwnFills` |
| `TradingSimulation.publish` | `scheduleMarketDataDeliveries`, затем `scheduleOwnReportDeliveries` |
| `TradingSimulation.controlNow` | `replayMissingMarketData`, `verifyInconsistentReconciliationRejected`, `reconcileFromExchangeAuthority`, `scheduleSessionRollover` |
| `PreTradeRiskManager.reserve` | `reserveWithinLimits` → `checkOrderLimits` → `reserveCandidateOrder` |
| `PreTradeRiskManager.calculate` | `accumulateOrderExposure` для каждой заявки, затем `aggregateAccountAndInstrumentExposure` |
| `QuoteManager.maintainQuote` | `cancelQuoteIfChanged` для существующей заявки или `submitNewQuote` для свободного слота |
| `SimulatedTradingClient.own` | `verifyDuplicateOwnReport` для повторной доставки; иначе `bufferOwnReport` и `applyContiguousOwnReports` |

Private helpers выполняются тем же Java thread, не создают новых очередей и не
снимают существующие locks. Поведение не менялось: snapshots/replay проверяются тестами.

У ITCH два уровня commit. `ItchFeedHandler` применяет непрерывную последовательность
к candidate book и лишь после всех проверок заменяет book/tracker/pending.
`ItchSessionReceiver.installSnapshot` восстанавливает отдельный handler из snapshot
и накопленных live messages; active заменяется только при отсутствии gaps.
При payload/domain/capacity error receiver становится FAILED, прежний active book
сохраняется. Framing и foreign-session rejection происходят до этого fail-closed блока
и не меняют состояние epoch. Обычный duplicate может менять diagnostic lastDisposition,
при этом книга и sequence остаются прежними.

В adapter преобразования названы явно: `toBookSide`, `toPriceTicks`,
`requirePositiveOrderReference`. ITCH Cancel с количеством, равным остатку,
превращается в `BookEvent.Delete`; частичное снятие — в `CancelPartial`.
Для Execute меняется указанный order ID, execution price не переоценивает цену заявки в L3.

## Как читать в debugger

В проект добавлена IntelliJ run configuration **Trading Flow Walkthrough**.
Выберите её и нажмите **Debug** (Shift+F9). 12 ноября 2026 в открытой IDE настроены
line breakpoints: перед `s.seed(...)` в test, на `System.out.printf(...)` в test-методе `trace`,
перед `switch (event)` в `TradingSimulation.handle`. После рефакторинга номера строк
меняются, ориентируйтесь на эти выражения и методы. Breakpoints относятся к локальному
workspace IDE; на другом checkout поставьте их заново через Ctrl+F8.

F9 продолжает до следующего breakpoint, F8 выполняет текущую строку,
F7 входит внутрь вызова. В handle смотрите `event` и `this`; в trace — `stage`,
`account`, `inventory`, `orders` и `s`. Можно отключить breakpoint в handle,
если хотите проходить только 11 завершённых этапов. Ctrl+Shift+F8 открывает список breakpoints.

Откройте test и запустите **Debug** у `followsOneRoundTripAcrossDeliveryBoundaries`.
Поставьте breakpoint на `s.drain(1)` в `until`; Step Into ведёт в настоящий event loop.
В `TradingSimulation.handle` удобно видеть тип payload и следить за одним событием.
На строках `trace` можно останавливаться после каждого законченного этапа.

Смотрите `s.scheduler.snapshot().queued()` (следующая доставка и correlation),
`s.exchange.engine.snapshot()` (истина exchange), `s.client.book()` (видимый клиенту рынок),
`s.client.risk.orders()` (own lifecycle), `s.client.risk.snapshot()` (exposure),
`s.client.quotes.snapshot()` (accounting). В середине доставки exchange и client
намеренно расходятся; полный `s.snapshot()` разрешён только после опустошения очереди.

Strategy evaluation здесь запускается явно. Получение пакета или fill само по себе
не вызывает новое котирование: следующий `evaluate` использует обновлённый inventory.
Scenario проверяет happy path в одной JVM, одним owner thread. FIX/OUCH wire hop,
реальная сеть, recovery, kill и races покрываются другими tests либо находятся за
границами текущей simulation; этот walkthrough их не демонстрирует.
