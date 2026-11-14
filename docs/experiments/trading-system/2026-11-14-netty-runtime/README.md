# LLT-025.1 — Netty Multi-Instrument Trading Engine Runtime

Новое [ТЗ от 14 ноября 2026](specification.md), [inspection](inspection.md).
Реализация Codex по прямому запросу, не самостоятельная работа учащегося.
Результаты и текущий статус LIVE validation: [verification](verification.md).

## Запуск

JDK21, из корня workspace:

```powershell
# По умолчанию FIXTURE_REPLAY, без интернета
.\gradlew.bat :trading-system:run
.\gradlew.bat :trading-system:run --args="--mode=fixture --venue=binance-spot --symbols=BTCUSDT,ETHUSDT,SOLUSDT"
# Явное публичное подключение, ограниченное время
.\gradlew.bat :trading-system:run --args="--mode=live --venue=binance-spot --symbols=BTCUSDT,ETHUSDT,SOLUSDT --duration-seconds=60"
# Installed application
.\gradlew.bat :trading-system:installDist
.\trading-system\build\install\trading-system\bin\trading-system.bat --mode=fixture
# Прежние offline matching/risk scenarios
.\gradlew.bat :trading-system:simulationDemo
.\gradlew.bat :trading-system:run --args="--mode=simulation"
```

Main class — `org.hft.engine.cli.TradingEngineMain`. Default symbols находятся в
`trading-system/src/main/resources/trading-engine.properties`, не в Java-коде.
`--symbols` меняет состав при запуске. Fixture scenario поддерживает configured subsets
из поставляемых fixtures; отсутствующий symbol отклоняется, его данные не выдумываются.

Дополнительный properties-файл: `--config=C:/path/runtime.properties`. JavaExec работает
из trading-system; для внешних файлов удобны absolute paths. Параметры: snapshotLimit,
maxFrameBytes, maxHttpBytes, maxBufferedUpdatesPerSymbol, maxBufferedBytesPerSymbol,
maxPriceLevelsPerSide, maxAttempts, snapshotTimeoutMillis, retryMillis, staleMillis,
statusMillis, shutdownMillis, durationSeconds, hypotheticalInventory; точные property names
и defaults — в NettyConfiguration.load. Реальные orders, не-SHADOW strategy, несколько
event loops, другой venue и update speed отклоняются при startup.

## Архитектура и ownership

```mermaid
flowchart TD
  Main[Main: config / fixtures / SSL trust setup] --> E[ONE NioEventLoopGroup: owner EventLoop]
  X[Public exchangeInfo HTTPS] --> E
  W[Binance combined WSS depth stream] --> E
  E --> D[Bounded JSON decoder + symbol/stream checks]
  D --> R[MarketDataRouter]
  R --> B[BTC InstrumentContext]
  R --> H[ETH InstrumentContext]
  R --> S[SOL InstrumentContext]
  B --> L[L2 books + per-symbol synchronization]
  H --> L
  S --> L
  L --> Q[Existing InventoryAwareStrategy via shadow adapter]
  Q --> V[Immutable volatile status]
  V --> C[Main console: periodic aggregate output]
  Snap[Async HTTPS snapshots on same EventLoop] --> L
```

| Mutable state | Owner |
|---|---|
| WSS/HTTPS channels, reconnect/pacing timers | тот же Netty EventLoop |
| Router, per-symbol buffers/generation/sequence/freshness | тот же Netty EventLoop |
| L2 book, hypothetical inventory view, SHADOW decisions | тот же Netty EventLoop |
| Counters/histogram/periodic status publication | тот же Netty EventLoop |
| Startup properties/resources/trust setup | main, до callback processing |
| Console output и terminal checksum serialization | main, вне EventLoop |

InstrumentContext и router централизованно проверяют `owner.inEventLoop()` на mutations
и owner queries. Внешние callbacks перепланируются через owner.execute; Netty channels
закреплены за тем же owner. Status/Report — detached immutable records, volatile/future
публикуют результаты main thread. Наружу не выдаются mutable maps/books из contexts.

InstrumentContext — объект состояния, а не процесс или thread. Router делает lookup по
symbol и вызывает нужный context последовательно. Поэтому BTC/ETH/SOL используют одну JVM
и один thread, сохраняя независимые book/sequence/recovery. Общий account risk не дублируется:
в этих read-only режимах risk/tracker/gateway вообще не создаются.

Новых application SPSC/MPSC нет: callbacks сразу применяют события на owner. Netty использует
свои внутренние scheduling primitives. Прежние RuntimeSpsc/RuntimeMpsc нужны только explicit
offline compatibility runtime. Old simulation/real simulated fills остаются отдельным сценарием.

## Binance transport и L2

LIVE использует только `wss://data-stream.binance.vision:443` и `https://data-api.binance.vision`.
Сначала загружается exchangeInfo, затем открывается combined depth@100ms stream и начинается
snapshot bootstrap. Ни один depth frame не нужно интерпретировать до появления metadata.
WSS и REST channels используют Netty NIO, certificate trust и HTTPS hostname verification/SNI.
DNS — asynchronous Netty resolver на том же EventLoop. TLS trust загружается при startup;
проверка сертификатов не отключается. Test-only transport seam допускает только loopback.

Pipeline: SslHandler → HTTP codec → bounded aggregator → WebSocket protocol handler →
bounded fragmented-frame aggregator → frame handler. Ping/Pong сохраняет payload, close/
serverShutdown вызывает disconnect/reconnect. WSS ротация запланирована до24h; read-idle
timeout45s учитывает ожидаемые server pings. Reconnect — один pending task, bounded attempts,
exponential backoff + jitter; нет tight reconnect loop. Combined subscription не отправляет
дополнительные subscribe/control messages на каждый market update.

REST ограничен GET exchangeInfo/depth, размером response и deadline. Всего не более
symbols+1 pending requests; новый request того же symbol отменяет прежний. Pacing общий:
не чаще1s, а при snapshotLimit>1000 —3s, с учётом опубликованного веса depth requests.
429/418 блокируют отправку до Retry-After; startup/recovery budgets остаются bounded.
Общий IP может использоваться другими процессами: это не полный venue-wide rate limiter.

Binance diff depth — агрегированные price levels. L2OrderBook хранит TreeMap price→quantity,
update SET-ит quantity, zero удаляет level. L3 OrderBook/ITCH/FIFO не менялись; synthetic order IDs
не создаются. Snapshot видит ограниченный depth; уровни за его пределами известны только
после соответствующего diff, книга не объявляется полной биржевой L3.

Metadata содержит отдельные PRICE_FILTER tickSize и LOT_SIZE quantityStep для symbol.
Prices — long whole ticks, quantities — long step units. Decimal parsing точный, без double,
с checked conversion и запретом округления. Неверная precision, negative/overflow, duplicate
price в batch, crossed/locked L2 и capacity errors не публикуют частично обновлённую книгу.
Обе стороны проходят preparation до commit. Mid отображается через tickSize×(bid+ask)/2;
half-tick arithmetic существующей strategy не подменяет реальные единицы Binance.

## Synchronization и lifecycle

```mermaid
stateDiagram-v2
  [*] --> STARTING
  STARTING --> CONNECTING
  CONNECTING --> SYNCHRONIZING
  SYNCHRONIZING --> RUNNING: all required books ready
  RUNNING --> RECOVERING: local gap / stale / disconnect
  RECOVERING --> RUNNING: recovery successful
  SYNCHRONIZING --> DEGRADED: instrument retry exhaustion
  RECOVERING --> DEGRADED: instrument failed
  CONNECTING --> FAILED: global retry exhaustion
  RUNNING --> STOPPING: stop
  RECOVERING --> STOPPING: stop
  DEGRADED --> STOPPING: stop
  SYNCHRONIZING --> STOPPING: stop
  FAILED --> STOPPING: stop
  STOPPING --> STOPPED
```

Per-symbol: BUFFERING → SNAPSHOT_REQUESTED → REPLAYING → SYNCED.
Gap/invalid/stale закрывает readiness, затем RECOVERING/новый bootstrap. Global status
отражает неполную готовность, но здоровые peers продолжают обновляться и считать SHADOW.
Общий disconnect инвалидирует все contexts. Retry exhaustion оставляет FAILED context
до нового connection epoch/restart, не продолжает торговлю на повреждённых данных.

Bootstrap буферизует diffs, получает snapshot lastUpdateId, отклоняет слишком старый
snapshot по первому buffered U, удаляет u≤snapshot ID и требует bridge к следующему ID.
После этого старые u≤last игнорируются, U>last+1 означает gap, overlap допустим при покрытии
ожидаемого ID. Last ID публикуется после успешного применения. Snapshot responses привязаны
к generation; late responses ничего не меняют. Buffer replay работает chunks по64 updates,
передавая управление EventLoop между chunks. Snapshot/bridge timeouts и retries конечны.

Readiness/freshness и SHADOW quote visibility — разные проверки. Повторение старых/duplicate
updates не освежает active market для strategy. Даже до periodic freshness task устаревшие
shadow prices подавляются в опубликованном status. Конфликт/invalid во время REPLAYING
инвалидирует candidate до commit. Books остаются старым diagnostic view с bookReady=false.

## SHADOW strategy и read-only граница

ShadowStrategyAdapter вызывает существующую InventoryAwareStrategy с совместимым
MarketSnapshot и явно hypothetical InventorySnapshot. Defaults strategy сохранены;
размеры трактуются в quantity-step units соответствующего инструмента. Hypothetical inventory
по умолчанию0, задаётся конфигурацией, не меняется от public feed. Desired prices не выдаются
за venue-valid executable orders с пройденными notional/lot/risk checks.

В LIVE/fixtures нет ссылок на order-entry gateway, order reservations, собственные executions
или MatchingEngine. Нет подписанных API/keys/POST orders. Только explicit old simulation mode
использует прежние risk/gateway/own-order lifecycle и реальный существующий MatchingEngine.

## Bounds и диагностика

| Ресурс | Default | Поведение при превышении |
|---|---:|---|
| WebSocket frame/message | 1 MiB | exception + close + bounded reconnect |
| JSON payload | 1 MiB, bounded nesting/number/string sizes | invalidation / fail-closed |
| HTTP response | 2 MiB | close request, bounded retry |
| Bootstrap buffer | 10000 updates и8 MiB на symbol | explicit FAILED, нет silent truncation |
| Price levels | 20000 на side/symbol | no partial commit, bounded recovery |
| Snapshot/bridge deadline | 5000ms | bounded retry, default4 attempts |
| Pending HTTP | symbols+1; один на symbol | reject/cancel superseded request |
| Diagnostics retention |16 transitions/context,8 fixture checkpoints | bounded retention |

Слишком большой symbol set/depth и короткий timeout могут исчерпать budget из-за общего
REST pacing; такое состояние явно неготово. Bounds не являются универсальными Binance limits.

Status содержит seq/generation, attempts/gaps/invalid/duplicates, best/spread/mid, readiness,
shadow counts/reason и local receive age. Global metrics: messages/s, handler duration totals/max,
coarse duration buckets, scheduling lag, reconnect attempts, heap estimate и transport stages/
byte counts. Console печатает aggregate status раз в5s на main. Exchange timestamp и local
monotonic timestamps раздельны; их разность не объявляется точной network latency.

## Shutdown

Stop task на owner запрещает reconnect, отменяет periodic/retry/rotation/deadline tasks,
закрывает channels и DNS resolver, инвалидирует generations и подавляет поздние callbacks.
Уже принятые callbacks до stop boundary могут завершиться; после него books не меняются.
Terminal snapshots захватываются в STOPPING; их hashing/console — вне EventLoop.
shutdownGracefully имеет timeout, main/hook ждут только вне owner. Shutdown идемпотентен.
LIVE smoke имеет nonzero exit, если не достиг/не завершил synchronized state; fixtures не
используются как fallback к LIVE. Время ожидания bounded, это не hard real-time гарантия JVM/GC.

## Файлы и дальнейшая эволюция

Новые классы: engine/NettyConfiguration, NettyTradingRuntime; marketdata/InstrumentMetadata,
InstrumentContext, MarketDataRouter; marketdata/binance/BinanceDepthDecoder, BinanceNetworkClient,
BinanceWebSocketHandler, FixtureReplay; orderbook/L2OrderBook; strategy/ShadowStrategyAdapter;
engine/cli/SimulationRuntimeMain (прежний demo entry). TradingEngineMain теперь выбирает режимы.
Новые tests следуют этим packages; fixtures принадлежат system main resources.

Другой venue потребует его transport/decoder, metadata и synchronization semantics. L2 storage,
owner model и существующая strategy переиспользуются; router/source ports выделяются при реальной
второй интеграции. Нет заранее созданных enterprise layers или нового matching engine.

Известные ограничения: [verification](verification.md), особенно неподтверждённый внешний LIVE
результат. TreeMap baseline копирует стороны для atomic commit; это correctness baseline, не
оптимизированная HFT реализация. Один долгий handler задерживает все symbols/channels; метрики
показывают наблюдение, не latency target. JMH/CPU tuning не проводились. Roadmap v1.0 не менялся.
