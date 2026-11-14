# Bybit Spot adapter — LLT-025.2 extension

14 ноября 2026. По прямому запросу пользователя добавлен Bybit при сохранении Binance
и Coinbase. В одном процессе по-прежнему **ровно одна venue**, несколько symbols,
один Netty owner EventLoop. Default mode/venue не изменены: offline Coinbase FIXTURE_PAPER.

Bybit подключён как **public Spot L2**, не L3. Никаких API keys, private channels,
реальных заявок или нового Matching Engine. Paper pipeline и его policies прежние.

## Запуск

Из workspace root, Java21:

```powershell
# Offline protocol fixtures + S1–S5 paper scenarios
.\gradlew.bat :trading-system:run '--args=--venue=bybit-spot --symbols=BTCUSDT,ETHUSDT --mode=fixture-paper'
# Реальный рынок, только desired quotes
.\gradlew.bat :trading-system:run '--args=--venue=bybit-spot --symbols=BTCUSDT,ETHUSDT --mode=live-shadow --duration-seconds=40'
# Реальный рынок и локальные SIMULATED orders
.\gradlew.bat :trading-system:run '--args=--venue=bybit-spot --symbols=BTCUSDT,ETHUSDT --mode=live-paper --duration-seconds=40'
.\gradlew.bat :trading-system:installDist
```

Конфиг: `trading-system/config/bybit-paper.properties`.
Его можно передать через `--config=<absolute-path>` в CLI или IntelliJ main configuration.
`market.venue=BYBIT_SPOT`, `paper.symbols=BTCUSDT,ETHUSDT`, cash/notional — USDT.
Нельзя передать список venues вместо одной. Bybit Spot ограничен10 topics за subscribe;
config с >10 symbols отклоняется до сети. Доступные режимы и параметры paper lots/strategy
описаны в [основном runtime отчёте](../2026-11-14-paper-runtime/README.md).

## Границы и протокол

```text
ApplicationConfiguration: ONE venue
    → TradingApplication / ONE owner EventLoop
    → BybitMarketDataAdapter
        → public REST product metadata
        → WSS subscribe orderbook.full.<symbol>
        → bounded per-symbol buffer + fresh metadata / REST full snapshot
        → BybitBookContext + existing L2OrderBook
    → existing Strategy / QuoteManager / shared Risk / Gateway
    → separate PaperSession / existing matching or observed-liquidity policy
    → existing lifecycle / journal / accounting + reference calculation
```

Новые classes — `marketdata.bybit.BybitProtocol`, `BybitDecoder`, `BybitBookContext`,
`BybitMarketDataAdapter`. Изменены registration/config, fixture adapter и application
integration test. Dependencies/modules/threads/queues не добавлены.
Общий PublicMarketDataClient получил opt-in protocol heartbeat; Bybit отправляет
JSON `{op:ping}` каждые20s, timer отменяется при disconnect/shutdown. Binance/Coinbase
по умолчанию не отправляют этот JSON heartbeat.

Endpoints только:

- `wss://stream.bybit.com/v5/public/spot`
- `GET https://api.bybit.com/v5/market/instruments-info?category=spot&symbol=...`
- `GET https://api.bybit.com/v5/market/full_orderbook?category=spot&symbol=...`

Spot metadata использует `priceFilter.tickSize` и `lotSizeFilter.basePrecision`;
не derivatives `qtyStep`. Product должен иметь status Trading и quoteCoin USDT.
Числа — точные decimal strings, float conversions нет. JSON bounded, duplicate fields,
trailing data, неверные symbols/topics/scales/response codes отклоняются.

Используется **full orderbook channel**, а не depth50: его `u` документирован как
последовательный counter. `seq` — отдельная версия matching engine; прыжки `seq`
допустимы, сравнение `seq+1` не используется.

Bootstrap согласно Bybit:

1. Подписаться на `orderbook.full.<symbol>`, подтвердить subscription.
2. Буферизовать deltas; только после первого delta запросить fresh metadata и REST snapshot.
3. Snapshot должен иметь **точно совпадающую пару `(seq,u)`** с buffered delta.
   Более старые deltas отбросить; при недостаточно свежем/mismatched snapshot — bounded retry.
4. Snapshot ahead of buffer остаётся non-actionable до прихода exact anchor.
5. Установить candidate и replay оставшихся deltas по64 за owner turn.
6. В SYNCED требовать `u=lastU+1`; duplicate/older update не продлевает freshness.
   `seq` может перескакивать, decrease отбрасывается.

Gap, malformed update, stale, disconnect закрывают readiness. `u=1` означает reset:
новый generation, fresh metadata и snapshot, старые callbacks не могут активировать книгу.
Изменение tick/quantity scale безопасно обрабатывается market adapter; действующая paper
session при изменении scales останавливается с явной ошибкой и требует restart с account
authority, чтобы не переинтерпретировать существующие orders/accounting в новых ticks.

Snapshot/deltas — SET quantity, 0 delete. Существующий L2OrderBook валидирует обе стороны
атомарно; нет fake order IDs/FIFO. Все mutable операции — на owner; наружу immutable views.

## Bounds и recovery

- Frame1MiB default; HTTP32MiB default; owner JSON parser с depth/string/number bounds.
- Bootstrap per symbol:10000 deltas /8MiB; overflow → FAILED, без silent loss.
- L2 price levels per side:20000 default. REST full endpoint возвращает до10000 уровней
  на сторону: за initial snapshot range полнота не гарантируется; RPI liquidity отсутствует.
- Metadata/snapshot/anchor deadline15s default, attempts4, backoff1s; first-delta и
  subscription acknowledgement также имеют deadline. Все timers отменяются на stop.
- HTTP concurrency <=symbols+1, pacing1s; HTTP429 Retry-After обрабатывается общим transport.
- Recovery локальна для market book; paper dispatch остаётся fail-closed до existing
  explicit reconciliation/authorized reset. Reconnect не считается order cancellation.
- Новые queues/SPSC/MPSC не добавлены; paper event overflow и unknown-send policies прежние.

## Исправление общего startup gate

Live paper smoke обнаружил: первая пустая book view ошибочно добавляла instrument
в recovery-suspended set ещё до первой синхронизации. Исправлено в PaperSession:
empty initial bootstrap не требует operator reset, но market readiness по-прежнему false.
После первого SYNCED любое реальное опустошение/gap требует обычного authorized recovery.
Добавлены tests для обоих случаев и для запрета изменения scale существующего paper state.
Первый diagnostic live run с этим дефектом сохранён отдельно; успешный результат после
исправления не подменяется им.

## Проверка

[Raw build/live/demo evidence и результаты](verification.md). Network не нужен для tests.
S1–S5 теперь проходят для всех3 adapters × FIFO/PRO_RATA, с повторным exact Report equality.
Public Bybit updates не создают own fills; observed liquidity и paper state разделены.
Нулевое число LIVE_PAPER fills при пассивных quotes допустимо и не меняет execution policy.
Simulated PnL не является обещанием реальной доходности.
Исторические Binance/Coinbase отчёты/manifests не переписываются.

Первичные источники:
[Bybit full L2 synchronization](https://bybit-exchange.github.io/docs/v5/websocket/public/full-ob),
[REST full snapshot и depth bound](https://bybit-exchange.github.io/docs/v5/market/full-ob),
[Spot metadata](https://bybit-exchange.github.io/docs/v5/market/instrument),
[public connection / heartbeat / subscription limits](https://bybit-exchange.github.io/docs/v5/ws/connect).
