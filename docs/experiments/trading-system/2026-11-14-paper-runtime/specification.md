# LLT-025.2 — Live Market Data & Paper Order Execution

## Контекст

Проект: `C:\Users\progg\IdeaProjects\low-latency-trading`

Roadmap: Java Low-Latency / HFT Engineer v1.0

Stage 7 — Final Trading Engine.

Продолжаем LLT-025.1 с Netty-based Trading Engine, Coinbase Exchange L3, multi-instrument routing и single-owner EventLoop.

**Цель:** подключить к реальным market-data snapshots существующие Strategy, Quote Manager, Risk Manager, Gateway Control, OwnOrderTracker и Accounting через полностью локальный Paper Order Gateway.

Никакие настоящие заявки на Coinbase не отправлять.

Если LLT-025.1 фактически ещё не реализована, сначала провести inspection и явно указать отсутствующие зависимости. Не создавать фиктивные реализации этих компонентов, чтобы формально объявить LLT-025.2 завершённой.

## 1. Архитектура

Целевой поток:

```text
Coinbase L3 / Fixture Replay
         |
Netty MarketDataAdapter
         |
Per-Instrument L3 Book
         |
L2 Projection
         |
MarketMakingStrategy
         |
QuoteManager
         |
PreTradeRiskManager
         |
GatewayControl
         |
PaperOrderGateway
         |
PaperExecutionSimulator
         |
OwnOrderTracker + ExecutionJournal
         |
Position / Cash / MTM / Markout
```

Все операции внутри одной JVM.

Для Trading Engine использовать существующий единственный owner EventLoop.

Не добавлять отдельный Thread на инструмент.

Не добавлять SPSC/MPSC без обоснованной необходимости.

Не менять существующие торговые доменные модели ради paper simulation, если достаточно адаптера.

## 2. Режимы приложения

Поддержать минимум:

- `FIXTURE_PAPER` — offline воспроизведение рыночных событий и детерминированные simulated executions.
- `LIVE_PAPER` — настоящий Coinbase market-data feed, локальные виртуальные заявки.
- `LIVE_SHADOW` — только расчёт desired quotes, без отправки даже в paper gateway.

Режим по умолчанию: `FIXTURE_PAPER`.

Настоящий authenticated order-entry API должен быть полностью недоступен из этих режимов.

Никаких API keys.

## 3. Paper Order Gateway

Добавить адаптер поверх уже реализованной модели торговых команд.

Предполагаемые операции:

```java
interface PaperOrderGateway {
    void submit(OrderCommand command);
    void cancel(CancelCommand command);
}
```

Адаптировать к существующим контрактам.

Gateway не должен самостоятельно обходить Risk Manager.

Все команды проходят:

```text
QuoteManager
    → Risk
    → GatewayControl
    → PaperOrderGateway
```

Поддержать:

- New.
- Cancel.
- Replace, если поддерживается существующим lifecycle.
- ACK.
- Reject.
- Partial Fill.
- Full Fill.
- Pending Cancel.
- Cancel Ack.
- Unknown Send Outcome.
- Duplicate simulated execution.
- Reconciliation.

Нельзя напрямую изменять position или cash из PaperOrderGateway.

Он обязан генерировать execution events, которые обрабатываются существующими OwnOrderTracker и Accounting.

## 4. Разделение рыночной и виртуальной книги

Coinbase L3 Book — read-only относительно собственных paper orders.

Запрещено вставлять simulated orders в реальный реконструированный рынок как будто Coinbase их приняла.

Отдельная модель `PaperOrderState` должна содержать:

- Client order ID.
- Instrument.
- Side.
- Limit price.
- Original quantity.
- Remaining quantity.
- Cumulative filled quantity.
- Order status.
- Simulated exchange order ID.
- Creation/ack/cancel logical sequence.
- Execution policy.

У всех simulated execution IDs должен быть независимый namespace.

Публичный Coinbase `order_id` нельзя использовать как идентификатор нашей paper order.

## 5. Paper Execution Policies

### 5.1. MARKETABLE_ONLY

Базовая политика для LIVE_PAPER.

При поступлении разрешённой заявки проверить, является ли она marketable относительно последнего синхронизированного market snapshot.

Для BUY:

- Сопоставлять доступные ASK levels с ценой не выше лимитной BUY-цены.

Для SELL:

- Сопоставлять доступные BID levels с ценой не ниже лимитной SELL-цены.

Учитывать доступное отображаемое количество на уровнях и явно заданную модель частичного исполнения.

Не допускать fill вне предельной цены лимитной заявки.

Не создавать исполнение, если market-data state stale или desynchronized.

Отчёт должен явно указывать, что это модель немедленного исполнения на наблюдаемой ликвидности, а не гарантированный реальный результат.

Если одна и та же отображаемая ликвидность может быть использована несколькими paper commands, simulator должен иметь локальный consumption ledger, чтобы не исполнять неограниченный виртуальный объём по одному неизменившемуся snapshot.

Consumption ledger не должен мутировать authoritative public L3.

Если достоверно актуализировать доступный объём невозможно, отказать в новом paper execution либо использовать явно ограниченную консервативную политику.

Passive limit orders остаются рабочими до Cancel или отдельного разрешённого simulation trigger. Простое касание лучшей цены не создаёт автоматический fill.

### 5.2. DETERMINISTIC_EXCHANGE

Использовать существующий Matching Engine для offline fixture scenarios.

Симулируемые внешние заявки и собственные paper orders исполняются по FIFO или Pro-Rata согласно существующей конфигурации.

Ожидается сохранение всех существующих matching invariants.

Реальные публичные Coinbase executions не должны вторично добавляться как собственные fills.

Данная политика предназначена для correctness-тестирования, а не для заявления точности исполнения реальных Coinbase orders.

## 6. Multi-Instrument

Начальная конфигурация:

```properties
paper.symbols=BTC-USD,ETH-USD
paper.initialCashUsd=100000
paper.initialPosition.BTC-USD=0
paper.initialPosition.ETH-USD=0
paper.realOrdersEnabled=false
```

Это учебные значения.

Для каждого инструмента поддерживать отдельные:

- Working orders.
- Position.
- Price/quantity scales.
- Strategy parameters.
- Order lifecycle state.
- Markout observations.

При этом shared Risk Manager должен учитывать общий USD cash/notional budget.

Нельзя сравнивать или суммировать price ticks разных инструментов как одну денежную единицу.

Сохранять явное преобразование fixed-point price × quantity в quote-currency notional с проверкой overflow.

## 7. Strategy Integration

Переиспользовать существующую MarketMakingStrategy.

Переиспользовать QuoteManager с Cancel → Ack → New.

Для каждого инструмента Strategy получает актуальный L2Projection из соответствующего L3 Book.

Если MarketSnapshot не готов:

- Не отправлять новые risk-increasing paper orders.
- Пометить quotes как non-actionable.
- Сохранить корректный lifecycle ранее отправленных paper orders.
- Выполнить определённую cancel/recovery policy.

Не блокировать Netty EventLoop ожиданием исполнения.

## 8. Netty EventLoop Ownership

Все mutable trading operations выполняются на одном owner EventLoop.

Paper Simulator должен доставлять acknowledgement и execution events через EventLoop scheduled tasks либо непосредственную последовательную публикацию через существующий event dispatcher.

Нельзя выполнять независимые callbacks из другого thread с прямой мутацией Risk или OwnOrderTracker.

Избегать рекурсивного цикла Strategy → PaperGateway → Fill → Strategy.

Использовать ограниченный event dispatch / scheduled callback processing с контролем максимального количества событий.

Все delays для offline fixtures должны задаваться детерминированными logical timestamps.

## 9. Accounting

Существующая бухгалтерия должна учитывать:

- Initial cash.
- Position per instrument.
- Average entry price, если это уже предусмотрено.
- Realized PnL при закрытии позиции.
- Unrealized MTM.
- Commissions согласно явно выбранной конфигурации.
- Total simulated fills.
- Order count.
- Rejects.
- Cancel requests.
- Risk limit violations.

По умолчанию комиссии в deterministic fixture tests могут быть нулевыми.

В LIVE_PAPER необходимо явно отображать применённую модель fees/slippage, даже если они отключены.

Не использовать торговые результаты для утверждений о прибыльности стратегии без анализа предположений исполнения.

Проверять accounting независимым reference ledger.

## 10. Failure Handling

Обязательные сценарии:

1. Market-data disconnect.
2. Sequence gap.
3. Stale book.
4. Duplicate execution.
5. Out-of-order execution/cancel.
6. Unknown paper gateway outcome.
7. Kill switch.
8. Risk rejection.
9. Reconnect.
10. Authoritative paper-state reconciliation.
11. Graceful shutdown с открытыми заявками.
12. Recovery отдельного инструмента без повреждения остальных.

После disconnect нельзя утверждать, что paper order отменена, пока это не подтверждено правилами соответствующего локального simulator.

Для LIVE_PAPER необходимо зафиксировать политику судьбы working paper orders при потере реального market feed: безопасная остановка исполнения, cancel simulation или explicit reconciliation.

Не освобождать risk reservations только потому, что WebSocket отключился.

## 11. Offline Integration Scenarios

Реализовать минимум пять детерминированных сценариев.

### S1 — Stable Market

BTC/ETH книги синхронизированы.

Стратегия создаёт quote decisions.

Paper Gateway принимает разрешённые заявки.

Корректно поддерживаются working orders.

### S2 — Marketable Order

BUY пересекает лучший ASK.

Paper Simulator генерирует simulated ACK и Fill.

OwnOrderTracker, Risk и Accounting согласованы.

### S3 — Partial Fill + Cancel

Частичное исполнение.

Затем Cancel.

Проверить cumulative quantity, leaves, position и outstanding risk.

### S4 — Adverse Selection

BUY исполняется по условной модели.

Рынок затем движется вниз.

Markout и MTM корректно отражают неблагоприятный результат.

### S5 — Recovery / Kill

Во время активных paper orders происходит market-data gap.

Trading readiness отключается.

Проводится recovery/reconciliation.

Только после успешных проверок и authorized reset разрешается продолжение торговли.

Все сценарии выполнять для существующих поддерживаемых matching policies там, где используется DETERMINISTIC_EXCHANGE.

## 12. Live Paper Demo

При доступности Coinbase feed запустить LIVE_PAPER минимум для BTC-USD и ETH-USD.

Вывести периодические агрегированные показатели:

```text
Mode: LIVE_PAPER
Venue: Coinbase Exchange

BTC-USD
  Market: SYNCED
  Best Bid: ...
  Best Ask: ...
  Paper Position: ...
  Working Paper Orders: ...
  Simulated PnL: ...

ETH-USD
  Market: SYNCED
  Best Bid: ...
  Best Ask: ...
  Paper Position: ...
  Working Paper Orders: ...
  Simulated PnL: ...

Account
  Initial Paper Cash: ...
  Available Paper Cash: ...
  Reserved Paper Notional: ...
  Simulated MTM: ...
```

Все paper orders/fills должны иметь явную маркировку `SIMULATED`.

Live demo не обязано создавать fill. Если заявки пассивные и не исполнились по выбранной модели, это допустимый результат.

Не изменять execution policy только ради получения красивого PnL.

## 13. Tests

Добавить JUnit tests:

- Marketable BUY/SELL.
- Non-marketable order остаётся working.
- Partial displayed-liquidity execution.
- Limit-price protection.
- Local consumption ledger.
- No paper mutation of Coinbase L3.
- Per-instrument state isolation.
- Shared account risk.
- Fixed-point accounting.
- Duplicate execution.
- Unknown send.
- Cancel/fill race.
- Kill switch.
- Desynchronization.
- Reconciliation.
- Single-thread ownership.
- No recursion / unbounded event loop.
- Deterministic fixture replay.

Для тестов не нужен интернет.

Полные исходные regression tests должны продолжать проходить.

R1–R4 hashes не должны измениться без явного и обоснованного изменения прежней simulation semantics.

## 14. Verification

Выполнить:

1. Full clean build.
2. Existing Stage 6 regression suite.
3. LLT-025.1 runtime tests.
4. LLT-025.2 paper tests.
5. Offline deterministic demo.
6. Independent accounting oracle.
7. Reconciliation scenarios.
8. Optional LIVE_PAPER smoke test.

Не отключать tests ради успешного build.

Не заявлять результат LIVE demo, если подключение к сети фактически не состоялось.

## 15. Документация и отчёт

Создать README с описанием:

- Market Book vs Paper Orders.
- Реальные market events vs simulated executions.
- Архитектуры одного Netty EventLoop.
- Execution policies.
- Multi-instrument state.
- Shared risk.
- Accounting and PnL.
- Limitations of paper fills.
- Recovery behavior.
- Tests and reproducibility.
- Как запустить FIXTURE_PAPER, LIVE_SHADOW и LIVE_PAPER.

В итоговом отчёте привести:

- Изменённые модули и классы.
- Результаты clean build.
- Количество тестов.
- Exact replay/authority verification.
- Результаты S1–S5.
- Paper state после каждого сценария.
- Live smoke test result.
- Ограничения, не позволяющие считать simulated PnL реальной доходностью.

## 16. Критерии приёмки

LLT-025.2 считается завершённой при следующих условиях:

- Реальные market data проходят через существующий trading pipeline.
- Strategy, Risk, Gateway и OwnOrderTracker действительно переиспользуются.
- Paper orders не загрязняют reconstructed market book.
- Simulated fills корректно проходят execution lifecycle.
- Cash/position/risk согласованы с независимым oracle.
- Несколько инструментов работают в одной JVM.
- Все мутации принадлежат одному Netty owner EventLoop.
- Реальная отправка заявок технически запрещена.
- Recovery fail-closed.
- Полный clean build PASS.
- Offline integration scenarios PASS.
- Live mode реализован, но обязательный автоматический build не зависит от доступности Coinbase.

Не выполнять performance tuning или JMH в рамках этой лабораторной.

Главная цель — полная функциональная интеграция живых рыночных данных и бумажного исполнения заявок, без утверждений об эквивалентности реальному биржевому исполнению.
