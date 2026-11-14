# LLT-025.2 — configurable venue, L3 and paper execution

14 ноября 2026. Реализация Codex по прямому запросу пользователя.
[Исходное ТЗ](specification.md), [проверка и ограничения](verification.md).

Пользователь уточнил исходное ТЗ: сохранить Binance, добавить Coinbase L3, выбирать
ровно одну биржу и список инструментов при старте. После реального ответа Coinbase
пользователь разрешил API key **только для market data**. Real order entry запрещён.
Отсутствие ключа сейчас блокирует проверку authenticated LIVE Coinbase.

## Архитектура и зависимости

```mermaid
flowchart TD
  Config[Startup config: ONE venue + symbols] --> Factory[TradingApplication]
  Factory --> Owner[ONE Netty owner EventLoop]
  Binance[Binance Spot WSS + REST / L2] --> Transport[PublicMarketDataClient: verified TLS / GET + subscribe only]
  Coinbase[Coinbase Exchange FULL + REST level=3] --> Transport
  Transport --> Adapter[Selected MarketDataAdapter]
  Fixtures[Offline protocol fixtures] --> Adapter
  Adapter --> Market[Per-instrument authoritative public book]
  Market --> Projection[Immutable L2 view / Coinbase L2Projection]
  Projection --> Strategy[Existing InventoryAwareStrategy + QuoteManager]
  Strategy --> Risk[Existing shared PreTradeRiskManager]
  Risk --> Control[Existing GatewayControl]
  Control --> Paper[PaperSession: local OrderGateway]
  Paper --> Execution[MARKETABLE_ONLY or existing MatchingEngine]
  Execution --> Updates[SIMULATED OrderUpdate events / bounded dispatch]
  Updates --> Tracker[Existing OrderLifecycleTracker + ExecutionJournal]
  Tracker --> Accounting[Existing StrategyLedger + independent reference calculation]
```

Каждый mutable узел после startup принадлежит Owner. В LIVE_SHADOW PaperSession,
Risk, Gateway и виртуальные заявки вообще не создаются. Protocol details остаются
в `marketdata.binance` / `marketdata.coinbase`; общий transport не содержит названий
бирж, URL путей Binance или формата Binance stream. Factory выбирает адаптер один раз.
Добавление нового venue требует реализации адаптера и регистрации в startup factory;
динамическая загрузка arbitrary plugins и одновременная работа бирж не предусмотрены.

Gradle modules остаются `trading-system`, `trading-labs`, `memory-layout-lab`.
Изменён только system и документация; новых dependencies нет относительно LLT-025.1:
Netty BOM 4.2.20.Final (`codec-http`, `handler`, `resolver-dns`), Jackson databind 2.20.2.
JUnit Jupiter 6.0.0 сохранён. Domain book/matching/orders/risk не зависят от Netty.
Labs, JMH, historical reports и исходная simulation semantics не переписывались.

## Packages

| Package / class | Ответственность |
|---|---|
| `engine.ApplicationConfiguration` | Venue/modes/symbols, scales, strategy parameters и bounds до startup |
| `engine.TradingApplication` | Один owner, lifecycle, bounded dispatch/shutdown, immutable status |
| `engine.cli.TradingEngineMain` | Console вне owner, shutdown hook, fail-closed exit status |
| `marketdata.MarketDataAdapter` | Venue-neutral immutable `View` и lifecycle |
| `marketdata.transport` | Общие verified TLS/WSS/HTTP handlers, timers, reconnect и bounds |
| `marketdata.binance` | Прежний decoder/router/context U/u, BinanceProtocol и adapter |
| `marketdata.coinbase` | FULL channel, snapshot/bootstrap, UUID mapping, market-data HMAC |
| `paper` | PaperOrderState, PaperSession, S1–S5 fixture orchestration |
| `strategy.QuoteManager` | Прежний Cancel → Ack → New; добавлено точное tick/lot money conversion |

Сохранены `NettyTradingRuntime` и его исходные tests для LLT-025.1, а также старый
queued TradingEngine (`--mode=simulation`). Никакие новые SPSC/MPSC не добавлены.

## Ownership

| State | Writer | Передача наружу |
|---|---|---|
| Network channels, DNS callbacks, reconnect/snapshot timers | Owner EventLoop | Копия frame/body до ByteBuf release |
| Public Coinbase L3 / UUID index, Binance L2 | Owner EventLoop | Immutable bounded L2 view |
| Strategy, QuoteManager, shared Risk, GatewayControl | Owner EventLoop | Immutable status/accounting |
| Simulator orders, matching, consumption ledger, executions | Owner EventLoop | Immutable PaperOrderState / OrderUpdate |
| Existing tracker, execution journal, StrategyLedger | Owner EventLoop через Gateway/QuoteManager | Detached audit только по explicit verification |
| Configuration/fixtures/SSL trust | Main до start | Immutable values; IO не выполняется в trading callbacks |
| Console output / waiting | Main/shutdown hook | Volatile immutable status; futures publish completion |

Внутренние synchronized/safety checks прежних компонентов сохранены. Owner guard
стоит на адаптерах и PaperSession; mutable Risk не выдаётся из application API.
EventLoop serializes callbacks; volatile status / CompletableFuture дают publication
для читающего main. Нет второго trader thread или thread на instrument.

## Public market vs paper orders

Coinbase FULL events реконструируют **L3** через существующий OrderBook.apply.
UUID → positive long — внутренний bounded active-ID mapping. ADD/open, maker match,
done и size/price change адаптированы к инвариантам книги. `received/activate` не
добавляют resting order; unknown done/change допустимы для non-resting orders.
Нельзя превращать public match в собственный execution.

REST level=3 candidate строится порциями по 64 orders. После snapshot sequence S
buffered events <=S отбрасываются; остальные должны быть S+1,S+2,... . Replay также
идёт порциями 64, без публикации частично построенной книги. Требуется свежий bridge.
Gap, malformed event, disconnect, stale/crossed/empty book закрывают readiness.
Late snapshot другого generation игнорируется. Duplicate sequence не продлевает freshness.
Subscriptions acknowledgement должен подтвердить FULL для всех configured products
до REST bootstrap. Auth/subscription reject — FAILED, без бесконечного retry.

Snapshot REST не даёт доказательства исторического FIFO внутри одного price level:
сохраняется доступный snapshot order и дальнейший наблюдаемый event order. Никаких
утверждений о знании настоящей queue position Coinbase.

Binance остаётся **L2**: прежняя snapshot+U/u логика не выдаётся за L3.
Coinbase и Binance публикуют одинаковый market View; paper orders никогда не вставляются
в public books. Coinbase L2 view получен существующим L2Projection.

## Modes и конфигурация

Default: **FIXTURE_PAPER / COINBASE_EXCHANGE / BTC-USD,ETH-USD**.

| Mode | Market | Execution |
|---|---|---|
| FIXTURE_PAPER | Offline venue protocol fixtures, logical timestamps | DETERMINISTIC_EXCHANGE, existing FIFO/Pro-Rata |
| LIVE_PAPER | Selected real venue market data | MARKETABLE_ONLY, SIMULATED |
| LIVE_SHADOW | Selected real venue market data | Desired quotes only; no paper gateway |

Из корня workspace (JDK21):

```powershell
.\gradlew.bat :trading-system:run
.\gradlew.bat :trading-system:run '--args=--venue=binance-spot --symbols=BTCUSDT,ETHUSDT --mode=fixture-paper'
.\gradlew.bat :trading-system:run '--args=--venue=coinbase-exchange --symbols=BTC-USD,ETH-USD --mode=live-shadow --duration-seconds=60'
.\gradlew.bat :trading-system:run '--args=--venue=coinbase-exchange --symbols=BTC-USD,ETH-USD --mode=live-paper --duration-seconds=60'
.\gradlew.bat :trading-system:run '--args=--venue=binance-spot --symbols=BTCUSDT,ETHUSDT --mode=live-paper --duration-seconds=60'
.\gradlew.bat :trading-system:installDist
.\trading-system\build\install\trading-system\bin\trading-system.bat
```

`--config=<absolute-path.properties>` загружает file overrides; CLI overrides применяются
последними. Примеры: `trading-system/config/coinbase-paper.properties` и
`trading-system/config/binance-paper.properties`. В IntelliJ: Java21,
main `org.hft.engine.cli.TradingEngineMain`, arguments `--config=<absolute path>`.
В процессе может быть только один `market.venue`; смешанные symbols отклоняются.
Поддерживаются USD instruments Coinbase и USDT instruments Binance; денежные единицы
разных venues не суммируются и USD↔USDT parity/conversion не предполагается.
`paper.initialCashQuote` задаёт cash в quote currency выбранной биржи;
`paper.initialCashUsd` — compatibility alias для исходного Coinbase ТЗ.

Для каждого symbol доступны `paper.quantityUnit.<symbol>` (по умолчанию 0.01 base),
`strategy.quoteSize.<symbol>`, `strategy.targetInventory.<symbol>`,
`strategy.maxPosition.<symbol>`, `strategy.halfSpreadTicks.<symbol>`,
`strategy.sharesPerSkewTick.<symbol>`, `strategy.requoteThresholdTicks.<symbol>`,
`strategy.maxMarketAgeNanos.<symbol>`, `strategy.commandTtlNanos.<symbol>`.
Одна integer quantity — один настроенный paper lot. Размер lot должен быть кратен
exchange quantityStep, а tickSize × quantityUnit — точно представим в Risk MONEY_SCALE
1/10000 quote units. Иначе startup/metadata admission fail-closed; округления цены нет.
Например, tick=.01 и lot=.01 дают .0001 quote units за tick/lot.
Отображаемый объём округляется вниз до целого числа paper lots.
Начальные позиции поддерживаются нулевые; nonzero без priced authority отклоняются.
Ненулевые fee/slippage settings отклоняются; текущая явная модель — **fees=0, slippage=0**.

## Coinbase market-data credentials

На реальном public WSS сервер отклонил unauthenticated FULL: level2/level3/full требуют
authentication. Это подтверждено актуальной официальной документацией.
Разрешение пользователя на market-data key заменяет первоначальное «никаких API keys».

Нужен **Coinbase Exchange** key, secret и passphrase, с permission **View**,
без Trade/Transfer/Manage. [Где создать](https://exchange.coinbase.com/profile/api),
[инструкция Coinbase](https://help.coinbase.com/en/exchange/managing-my-account/how-to-create-an-api-key).
Advanced Trade/CDP JWT key не поддерживается этим Exchange HMAC adapter.
Доступ к Coinbase Exchange зависит от наличия соответствующего аккаунта; получение
обычного Coinbase retail/CDP key само по себе не предоставляет Exchange L3 доступ.

Перед запуском задать environment variables в окружении процесса Java/IDE:
`COINBASE_EXCHANGE_KEY`, `COINBASE_EXCHANGE_SECRET`, `COINBASE_EXCHANGE_PASSPHRASE`.
Не класть значения в CLI, properties, git или чат. После изменения parent environment
IDE/Codex может потребовать перезапуска. Отсутствующие credentials дают явную ошибку.

Подписывается только `timestamp + GET + /users/self/verify`, HMAC-SHA256 с base64-decoded
Exchange secret, отдельная подпись при reconnect. Метод не умеет подписывать произвольные
REST/order requests. HTTP transport имеет только GET metadata/book; WebSocket отправляет
только subscribe/Pong/Close. Authenticated order-entry implementation отсутствует.
Credentials.toString и ошибки не раскрывают values, error frames не печатаются целиком.

## Execution policies и shared risk

**MARKETABLE_ONLY** — немедленное моделирование по наблюдаемой ликвидности, не обещание
реального исполнения. BUY проходит ASK <= limit, SELL — BID >= limit, не более 100
projected levels и доступного количества. Passive orders остаются working, touching
market не создаёт fill. При stale/desync новое исполнение запрещено.
Lifetime high-water consumption ledger отдельно от public book вычитает уже использованный
объём по symbol/side/price. Reconnect, повторный snapshot и price revisit его не очищают.
Новая ликвидность признаётся только сверх уже использованного high-water amount:
это намеренная консервативная недооценка, не точная exchange queue model.

**DETERMINISTIC_EXCHANGE** использует существующий MatchingEngine и его allocation
policy. External fixture orders и own paper orders находятся в отдельном simulated
matching state; public Coinbase/Binance reconstruction туда не переносится как own orders.
Все fills приходят через SIM-E namespace OrderUpdate, tracker dedup и accounting.
New ACK, Reject, Pending Cancel, partial/full fill, Cancel Ack, cancel/fill race,
UNKNOWN и authoritative reconciliation проверяются offline. Direct Replace не добавлен:
сохраняется existing QuoteManager Cancel → Ack → New.

Общий PreTradeRiskManager резервирует notional в одной quote currency для всех symbols;
целочисленные strategy ticks преобразуются в цену одного lot до risk boundary.
Shared initial-cash guard дополнительно отклоняет New до ACK, если cash после предыдущих
fills не покрывает общий outstanding notional. Reservation не освобождается до reject/ack.
SELL допускает bounded simulated short position согласно risk/strategy limits; это не
модель spot custody, borrow или реального доступного баланса Coinbase.

Gateway не меняет cash/position. Simulator создаёт incremental OrderUpdate; существующие
OrderLifecycleTracker (actual OwnOrderTracker в коде), ExecutionJournal и StrategyLedger
применяют их. Денежный cash пересчитывается независимо по уникальным подтверждённым fills
и сверяется с half-tick accounting каждого symbol и positions Risk. MTM использует
последний mid соответствующего instrument, с явным market readiness рядом в status.
Average-entry/realized-PnL model в прежней бухгалтерии отсутствует и не была выдумана;
отчёт содержит cash, позиции, total MTM/PnL, fill count и next-observation markout.

## Lifecycle, recovery, bounds

Application: STARTING → RECOVERING → ACTIVE → DEGRADED; ошибки → FAILED;
shutdown → STOPPING → STOPPED. TERMINAL FAILED не заменяется успешным STOPPED.
Per Coinbase symbol: BUFFERING → SNAPSHOT_REQUESTED → REPLAYING → SYNCED;
gap/disconnect → DESYNCHRONIZED/RECOVERING → новый generation; retries exhausted → FAILED.
Paper readiness после feed recovery требует reconciliation и explicit authorization.
`TradingApplication.authorizeRecovery(operator)` ставит действие на owner, возвращает
future; reconnect сам не снимает ограничения. CLI автоматически reset не делает.
S5 показывает тот же explicit reset программно. При локальном gap requests на Cancel
для instrument поступают в отдельный paper simulator и требуют настоящих local ACK.

| Ресурс | Bound / overflow policy |
|---|---|
| Instruments | 1..20, одна venue |
| WSS message | 1 MiB default, max4 MiB; violation closes transport |
| REST body | 32 MiB default, max64 MiB; aggregation bound / explicit failure |
| Coinbase active public orders | 200000 на instrument; invalid snapshot/over-capacity → recovery/FAILED |
| Bootstrap updates | 10000 / 8 MiB per symbol; overflow FAILED, readiness false |
| Snapshot requests / bridge | Deadline15s default, attempts4, backoff1s; generation guard |
| Snapshot build / replay | 64 orders/events на owner turn |
| Pending HTTP | <= symbols+1; pacing1s, Binance deep snapshots3s, Retry-After |
| Paper command queue | 256; positive local NOT_SENT proof, no silent loss |
| Paper execution queue | 4096; overflow throws, kills dispatch, retains reservations/unresolved state |
| Paper history / consumption keys | paper.maxOrders=10000 default; bound rejects new work conservatively |
| Paper draining | <=64 commands +64 reports per owner turn; continuation scheduled, no Fill→Strategy recursion |
| Shutdown | <=64 bounded pump turns, then Netty shutdown deadline3s; incomplete obligations listed explicitly |

UNKNOWN send freezes simulator fills, keeps reservations and requires separate simulator
order authority. No priced execution is invented from CumQty. A critical incomplete
execution history cannot be reset by an order-only snapshot: remain halted/unresolved.
Session state/journal are in-memory. Persisted restart of live paper state is not provided;
restart creates a new explicitly virtual account, not a claim that old obligations vanished.
The old journal/restart replay runtime remains separately available via simulation mode.

## Evidence and limitations

[Verification](verification.md) contains exact counts, R1–R4, source hashes, scenario
states and honest LIVE result. Tests use no internet. Build includes all previous suites.
No JMH/performance tuning performed. Snapshot JSON parsing and bounded diagnostic views
still allocate; chunked book installation does not make JSON parsing zero-cost. A large
32 MiB JSON parse can delay the single owner; there is no production latency claim.
Coinbase authorized L3 stream and large REST bootstrap remain unverified without credentials.
Earlier partial HTTPS responses on this machine remain an unresolved transport/environment
issue, independent of the proven subscription-authentication requirement.

Protocol primary sources:
[Coinbase authentication](https://docs.cdp.coinbase.com/exchange/websocket-feed/authentication),
[FULL channel / L3 semantics](https://docs.cdp.coinbase.com/exchange/websocket-feed/channels),
[level3 REST book](https://docs.cdp.coinbase.com/api-reference/exchange-api/rest-api/products/get-product-book).
