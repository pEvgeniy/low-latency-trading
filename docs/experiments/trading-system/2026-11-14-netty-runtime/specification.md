# ТЗ для Codex
## LLT-025.1 — Netty Multi-Instrument Trading Engine Runtime

**Проект:** Java Low-Latency / HFT Engineer — Roadmap v1.0  
**Этап:** Stage 7 — Final Trading Engine  
**Лабораторная:** LLT-025.1  
**Язык:** Java 21  
**Сборка:** Gradle  
**Корень проекта:** `C:\Users\progg\IdeaProjects\low-latency-trading`

---

# 0. Основная задача

Реализовать самостоятельное Java-приложение, которое использует Netty для подключения к публичному WebSocket market-data feed Binance Spot, одновременно обрабатывает несколько торговых инструментов и поддерживает локальное состояние каждого инструмента.

Пример инструментов:

- BTCUSDT
- ETHUSDT
- SOLUSDT

Приложение должно использовать **один Netty EventLoop для сетевых событий и торговой логики**.

Все изменения торгового состояния выполняются последовательно на одном owner thread.

Новые SPSC/MPSC очереди не нужны.

На текущем этапе приложение получает **настоящие рыночные данные**, но не отправляет реальные торговые заявки.

Нужно сохранить возможность использовать уже реализованный Exchange Simulator для отдельного offline simulation mode.

## 0.1. Ожидаемый конечный результат

После запуска в LIVE режиме приложение должно:

1. Установить защищённое WebSocket-соединение с Binance.
2. Подписаться на BTCUSDT, ETHUSDT и SOLUSDT.
3. Получать incremental depth updates.
4. Получать необходимые REST snapshots.
5. Создать и синхронизировать отдельный L2 Order Book для каждого инструмента.
6. Поддерживать актуальные best bid, best ask, spread и mid-price.
7. Передавать согласованные market snapshots в существующую стратегию для наблюдения и расчёта теоретических котировок.
8. Обнаруживать разрывы соединения, sequence gaps и некорректные данные.
9. Восстанавливать повреждённый или несинхронизированный стакан.
10. Показывать состояние инструментов и диагностические метрики.
11. Корректно завершать работу.

Всё приложение должно запускаться одним Java-процессом.

## 0.2. Что НЕ нужно реализовывать

На этом этапе не нужны:

- Реальные торговые заявки на Binance.
- Binance API keys и authenticated API.
- Real-money trading.
- Новая торговая стратегия.
- Новый Matching Engine.
- Микросервисы на каждый инструмент.
- Несколько JVM для обработки инструментов.
- Отдельные I/O threads на каждый символ.
- SPSC/MPSC для передачи событий от Netty к стратегии.
- Busy-spin loop.
- JMH и масштабная оптимизация.
- Kubernetes, Kafka, Spring Boot или REST API собственного приложения.
- Подключение нескольких бирж одновременно.
- Динамическое перераспределение инструментов между CPU cores.

Главная цель — правильная архитектура network runtime и multi-instrument state ownership.

---

# 1. Сначала изучить существующий проект

Перед внесением изменений выполнить inspection.

Изучить:

- `settings.gradle` / `settings.gradle.kts`.
- Все относящиеся к торговой системе `build.gradle` / `build.gradle.kts`.
- Существующий `trading-system`.
- LLT-024.1 simulation.
- LLT-024.2 performance harness.
- MarketMakingStrategy.
- L3 OrderBook и L2Projection.
- RiskManager.
- QuoteManager.
- GatewayControl.
- OwnOrderTracker.
- Matching Engine.
- Существующие Netty/NIO/Aeron лабораторные.
- Текущие тесты и README.

Не предполагать заранее, что конкретная папка является самостоятельным Gradle project.

**Не переносить весь существующий код в новый модуль.**

Выбрать минимальное место для application runtime, предпочтительно внутри существующей структуры `trading-system`.

Если требуется новый Gradle application module, он должен зависеть от существующих компонентов без циклических зависимостей.

Не создавать дублирующие реализации торговой бизнес-логики.

Зафиксировать результаты inspection и принятые решения в техническом отчёте.

---

# 2. Технологический стек

Использовать:

| Компонент | Технология |
|---|---|
| Runtime | Java 21 |
| Build | Gradle |
| Networking | Netty 4.2 |
| Network transport | NIO-based Netty EventLoop |
| Market Data | Binance Spot WebSocket |
| Snapshot API | Binance Spot public REST |
| Protocol | WebSocket over TLS |
| Data format | JSON |
| Price / quantity | Fixed-point integers |
| Testing | JUnit 5 + существующие test frameworks |
| Logging | Существующая инфраструктура проекта |
| Metrics | Локальные counters и latency statistics |

Ориентир версии Netty: `4.2.20.Final`, если она совместима с существующими dependencies. Не использовать старую или уязвимую версию без обоснования.

Для JSON использовать существующую библиотеку проекта, если она подходит. Иначе разрешается добавить Jackson.

Не добавлять Spring Boot только ради dependency injection.

---

# 3. Два режима приложения

Обязательно предусмотреть два режима.

## 3.1. LIVE_READ_ONLY

Подключение к реальным публичным market-data endpoints Binance Spot.

Использовать market-data-only инфраструктуру:

```text
WebSocket:
wss://data-stream.binance.vision:443

REST:
https://data-api.binance.vision
```

Пример combined subscription:

```text
/stream?streams=
  btcusdt@depth@100ms/
  ethusdt@depth@100ms/
  solusdt@depth@100ms
```

Фактический URL должен формироваться без пробелов и переносов строк.

Режим должен:

- Получать реальные depth updates.
- Синхронизировать L2 книги.
- Выполнять расчёт теоретических котировок при наличии совместимого market snapshot.
- Показывать котировки и метрики.
- Не генерировать реальные order-entry requests.
- Не изменять собственную позицию на основании рыночных сделок.
- Не создавать фиктивные fills из агрегированных L2 updates.

Любые решения стратегии в LIVE_READ_ONLY помечать как `SHADOW`, а не как исполненные торговые команды.

Если существующая стратегия требует собственного inventory, использовать явно конфигурируемое гипотетическое состояние, по умолчанию нулевое. Не выдавать его за реальное состояние биржевого аккаунта.

## 3.2. FIXTURE_REPLAY

Offline deterministic режим.

Должен работать без интернета.

Использовать заранее подготовленные WebSocket frames и REST snapshot fixtures.

Проводить их через тот же parsing, routing, synchronization и book update pipeline, что и LIVE_READ_ONLY.

Допускается использовать существующий Exchange Simulator в отдельном simulation scenario, где он формирует настоящие simulated fills.

Не подменять LIVE feed искусственными данными и не представлять FIXTURE_REPLAY как подключение к Binance.

**Режим по умолчанию — FIXTURE_REPLAY.**

LIVE_READ_ONLY должен включаться явно.

---

# 4. Целевая архитектура

```text
                  Binance Spot
                       |
                  WSS / HTTPS
                       |
              Netty EventLoop
                       |
             WebSocket Decoder
                       |
             MarketDataRouter
                       |
       +---------------+---------------+
       |               |               |
    BTCUSDT         ETHUSDT         SOLUSDT
       |               |               |
  DepthSync        DepthSync       DepthSync
       |               |               |
   L2 Book          L2 Book         L2 Book
       |               |               |
  MarketView       MarketView      MarketView
       |               |               |
   Strategy         Strategy        Strategy
       |               |               |
       +---------------+---------------+
                       |
              Shared Risk Domain
                       |
              SHADOW Decisions
                       |
                 Diagnostics
```

Все перечисленные компоненты находятся в одной JVM.

Все mutable market/trading states принадлежат одному owner thread.

Netty EventLoop выполняет:

- I/O callbacks.
- WebSocket decoding.
- Market data routing.
- Book updates.
- Strategy evaluation.
- Scheduled lifecycle/reconnect tasks.

Не выполнять внутри EventLoop блокирующие операции.

---

# 5. Netty EventLoop

Использовать один `NioEventLoopGroup(1)` для application-owned network channels.

При реализации не создавать дополнительные группы для каждого инструмента.

Допустимы служебные JVM threads для Gradle, logging или окружения, но mutable trading state должен изменяться исключительно на одном owner EventLoop.

## 5.1. Что происходит при получении события

```text
Netty receives WebSocket frame
           |
     Decode JSON
           |
    Resolve symbol
           |
    DepthSynchronizer
           |
       Update L2
           |
   Strategy evaluation
           |
     Return to Netty
```

Это последовательная обработка.

Не запускать `CompletableFuture.supplyAsync()` для обработки каждого сообщения.

Не создавать новый Thread для BTC, ETH или SOL.

## 5.2. Owner-thread enforcement

Все операции мутации состояния инструмента должны выполняться в owner EventLoop.

Предусмотреть проверку ownership в тестовом/диагностическом режиме.

Например:

```java
if (!eventLoop.inEventLoop()) {
    throw new IllegalStateException(
        "Trading state mutation outside owner EventLoop"
    );
}
```

Не обязательно вставлять такую проверку в каждый метод production hot path; достаточно централизовать владение состоянием и покрыть его тестами.

Если callback выполняется вне EventLoop, необходимо безопасно перепланировать его через `eventLoop.execute()`.

## 5.3. Неблокирующее выполнение

Внутри EventLoop запрещены:

- `Thread.sleep()`.
- `Future.get()` и блокирующие `join()`/`sync()`/`await()`.
- Синхронные HTTP-запросы.
- Блокирующий файловый I/O.
- Полный исторический replay.
- Длинные операции сериализации больших состояний.
- Ожидание ответа биржи.
- Бесконечный цикл обработки одного символа.

Использовать Netty scheduled tasks и asynchronous ChannelFuture listeners.

Если обработка отдельного сообщения требует слишком много времени, это нужно обнаруживать через instrumentation и фиксировать в отчёте, а не скрывать созданием дополнительных потоков.

---

# 6. Multi-Instrument Runtime

Создать один `MarketDataRouter`.

Его задача — определять инструмент и направлять событие в соответствующий `InstrumentContext`.

Рекомендуемый интерфейс:

```java
public interface MarketDataRouter {
    void onDepthUpdate(DepthUpdate update);
}
```

Идея контекста:

```java
final class InstrumentContext {
    private final InstrumentId instrumentId;
    private final L2OrderBook book;
    private final DepthSynchronizer synchronizer;
    private final MarketMakingStrategy strategy;
    private final InstrumentState state;
}
```

Типы примерные — адаптировать к существующим API.

## 6.1. Независимое состояние инструмента

У каждого инструмента свои:

- InstrumentId.
- Price tick size.
- Quantity scale.
- L2 Order Book.
- Depth sequence state.
- Snapshot bootstrap buffer.
- Data freshness state.
- Strategy parameters.
- Market snapshot.
- Diagnostics counters.

Изменение BTCUSDT не должно изменять ETHUSDT или SOLUSDT.

## 6.2. Общие компоненты

Общими могут быть:

- Netty EventLoop.
- WebSocket channel.
- MarketDataRouter.
- Connection lifecycle manager.
- Configuration.
- Metrics publisher.
- Risk domain для будущей торговли.

Существующий account-level RiskManager не нужно дублировать на каждый символ.

В LIVE_READ_ONLY реальные risk reservations и order lifecycle не выполняются.

## 6.3. Конфигурация

Список инструментов должен задаваться конфигурацией:

```properties
app.mode=FIXTURE_REPLAY

market.venue=BINANCE_SPOT
market.symbols=BTCUSDT,ETHUSDT,SOLUSDT

netty.eventLoopThreads=1

market.depthUpdateSpeed=100ms
market.snapshotLimit=1000

trading.realOrdersEnabled=false
strategy.mode=SHADOW
```

Формат конфигурации согласовать с существующим проектом.

Не зашивать список инструментов в Java-код.

В первом шаге достаточно выбора инструментов при запуске. Динамическая подписка на новые символы во время работы необязательна.

---

# 7. Binance WebSocket Client

Реализовать настоящий Netty WebSocket client.

Предпочтительная структура ChannelPipeline:

```text
SslHandler
    ↓
HttpClientCodec
    ↓
HttpObjectAggregator (bounded)
    ↓
WebSocketClientProtocolHandler
    ↓
MarketDataFrameHandler
```

Допускается эквивалентная корректная конфигурация Netty WebSocket client.

## 7.1. Требования

- WSS с проверкой сертификата и hostname.
- Асинхронный handshake.
- Корректная обработка TextWebSocketFrame.
- Корректная обработка Ping/Pong.
- Обработка CloseWebSocketFrame.
- Защита от чрезмерно больших frames.
- Ограничение размеров JSON payload.
- Правильный lifecycle Channel.
- Отсутствие утечек ByteBuf.
- Корректное освобождение ресурсов при disconnect/shutdown.

Нельзя отключать SSL certificate validation ради удобства.

Для reference-counted сообщений соблюдать Netty ownership/release contract.

Не сохранять ссылку на ByteBuf за пределами handler, если ownership не был явно передан.

## 7.2. Combined streams

Приложение должно поддерживать формат:

```json
{
  "stream": "btcusdt@depth@100ms",
  "data": {
    "e": "depthUpdate",
    "s": "BTCUSDT",
    "U": 100,
    "u": 105,
    "b": [],
    "a": []
  }
}
```

Проверять соответствие:

- Stream name.
- Payload symbol.
- Configured instrument list.

Неизвестный или несовместимый symbol должен быть обработан безопасно и зафиксирован в диагностике.

## 7.3. Binance limits

Учитывать опубликованные ограничения Binance Spot:

- Соединение ограничено примерно 24 часами.
- Сервер отправляет WebSocket ping.
- На управляющие сообщения действует rate limit.
- Есть ограничения на количество streams в соединении и частоту подключений.

Для первого шага достаточно трёх depth streams.

Не создавать частые reconnection loops.

Использовать bounded exponential backoff с jitter.

Учитывать `serverShutdown` event.

---

# 8. Важное ограничение: Binance L2 не является L3

Существующий L3 Order Book из Stage 6 хранит отдельные заявки с order IDs и FIFO priority.

Binance Spot public diff depth содержит только агрегированные quantities по ценовым уровням.

**Запрещено создавать фиктивные order IDs для восстановления L3 из этих данных.**

Нужно создать или переиспользовать отдельную L2-модель.

Пример:

```java
public interface L2OrderBook {

    void applySnapshot(DepthSnapshot snapshot);

    void applyUpdate(DepthUpdate update);

    MarketSnapshot snapshot();
}
```

Внутри могут использоваться упорядоченные primitive-oriented структуры или NavigableMap, если это соответствует текущему baseline.

Корректность важнее преждевременной оптимизации.

## 8.1. Семантика обновлений

Depth update означает установить агрегированную quantity на указанном price level.

Не прибавлять delta к существующему уровню.

Если quantity равна нулю — удалить price level.

Например:

```text
Current:
BID 100.00 -> quantity 5

Incoming:
BID 100.00 -> quantity 8

Result:
BID 100.00 -> quantity 8
```

Не `13`.

## 8.2. Fixed-point

Не использовать `double` для хранения рыночной цены и количества.

Использовать:

- instrument-specific tick size;
- integer price ticks;
- явно выбранный quantity scale;
- checked arithmetic;
- точный decimal parsing на входе.

Получать symbol metadata через публичный exchangeInfo endpoint или через детерминированные fixtures.

Не считать, что у BTC, ETH и SOL одинаковые tick sizes.

Не применять половинные тики из учебной стратегии напрямую как единицы измерения Binance без корректного преобразования.

Числа должны преобразовываться строго по заданной шкале, без незаметной потери точности.

Неверная decimal precision, overflow или несовместимый tick size должны приводить к контролируемой ошибке.

---

# 9. Snapshot + Incremental Depth Synchronization

Реализовать отдельный `DepthSynchronizer` на инструмент.

Это одна из главных задач LLT-025.1.

## 9.1. Bootstrap

На старте инструмента:

1. Открыть WebSocket stream.
2. Начать буферизацию depth updates.
3. Запросить REST depth snapshot.
4. Получить `lastUpdateId`.
5. Удалить устаревшие buffered updates.
6. Проверить, что первое применяемое обновление перекрывает ожидаемый sequence.
7. Применить snapshot.
8. Применить buffered updates в правильном порядке.
9. Перевести инструмент в `SYNCED`.

Использовать официальный Binance Spot алгоритм с полями `U`, `u` и `lastUpdateId`.

REST snapshot-запрос должен быть асинхронным и не блокировать Netty EventLoop.

REST responses должны иметь ограничение размера, timeout и контролируемую обработку ошибок.

Если snapshot слишком старый относительно начального buffered update, повторить bootstrap по документированному алгоритму, с ограничением числа попыток и задержками, соблюдающими API limits.

## 9.2. Sequence validation

Для очередного depth update:

- Старые полностью применённые updates игнорировать.
- Gap должен приводить к десинхронизации.
- Не применять updates с пропущенным sequence.
- Перекрывающиеся диапазоны обновлений обрабатывать согласно контракту Binance.
- Исключить двойное применение одного обновления.
- Обновлять last applied ID только после успешного применения всех изменений события.

## 9.3. Recovery

При обнаружении gap:

```text
SYNCED
   ↓
DESYNCHRONIZED
   ↓
BUFFERING
   ↓
SNAPSHOT_REQUESTED
   ↓
REPLAYING
   ↓
SYNCED
```

При этом:

- Не использовать старый book как актуальный для Strategy.
- Не генерировать SHADOW decisions по несинхронизированной книге.
- Не применять late response старого bootstrap к новой generation.
- Не оставлять буфер бесконечно растущим.
- Не объявлять `SYNCED` до успешного восстановления.

Каждый bootstrap/recovery attempt должен иметь generation ID.

Запоздалый REST response от предыдущей generation обязан игнорироваться.

## 9.4. Independent recovery per instrument

Если gap обнаружен только в BTCUSDT, ETHUSDT и SOLUSDT не должны терять синхронизацию без причины.

Если потеряно общее WebSocket-соединение, все инструменты, зависящие от него, должны перейти в состояние неготовности.

---

# 10. Управление памятью

Для каждого инструмента использовать bounded:

- Snapshot buffer.
- Incremental update buffer.
- Maximum WebSocket frame size.
- Maximum JSON payload.
- Maximum price levels per side.
- Diagnostic event retention.
- Pending asynchronous operations.

Например, начальные конфигурационные значения:

```properties
market.maxBufferedUpdatesPerSymbol=10000
market.maxPriceLevelsPerSide=20000
market.maxFrameBytes=1048576
market.snapshotTimeoutMillis=5000
```

Это учебные стартовые лимиты, а не универсальные значения для Binance.

Если лимит превышен:

- Зафиксировать причину.
- Пометить инструмент как неготовый.
- Не продолжать обработку повреждённой книги как корректной.
- Выполнить bounded recovery или контролируемый отказ.

Не применять silent truncation полного depth stream ради прохождения тестов.

Учитывать, что REST snapshot не гарантирует видимость абсолютно всех ценовых уровней за пределами лимита snapshot.

---

# 11. Strategy Integration

Переиспользовать MarketMakingStrategy из LLT-023.3.

Не писать вторую реализацию inventory skew.

Однако стратегия должна получать **L2-compatible MarketSnapshot**, а не L3 orders.

Если существующий `MarketSnapshot` уже подходит, использовать его.

Если нет — добавить минимальный adapter.

## 11.1. Shadow mode

После каждого корректно применённого market update можно вычислить:

- Best bid.
- Best ask.
- Mid-price.
- Spread.
- Desired bid.
- Desired ask.
- Причину отсутствия решения.

При этом в LIVE_READ_ONLY:

- Не вызывать live order gateway.
- Не создавать реальные reservations.
- Не изменять actual inventory.
- Не считать рыночные сделки собственными fills.
- Не запускать локальный Matching Engine для генерации фиктивных Binance executions.

Если market data не синхронизирована, стратегия должна получать явно обозначенное состояние not-ready и не выдавать котировки как применимые.

## 11.2. Shared risk architecture

Сохранить возможность общего RiskManager для нескольких инструментов.

Но не внедрять фиктивное account-level risk на живом Binance feed без реального order lifecycle.

В offline simulation mode использовать прежние RiskManager, GatewayControl, OwnOrderTracker и Matching Engine.

Для LIVE_READ_ONLY достаточен расчёт shadow strategy decisions.

---

# 12. Application Lifecycle

Создать единый lifecycle приложения:

```text
STARTING
   ↓
CONNECTING
   ↓
SYNCHRONIZING
   ↓
RUNNING
   ↓
STOPPING
   ↓
STOPPED
```

Дополнительные состояния:

- DEGRADED
- RECOVERING
- FAILED

## 12.1. Global vs instrument state

Различать:

**ApplicationState** — общее состояние приложения и соединения.

**InstrumentState** — состояние каждого инструмента.

Например:

```text
Application: RUNNING

BTCUSDT: SYNCED
ETHUSDT: RECOVERING
SOLUSDT: SYNCED
```

Приложение не обязано полностью прекращать приём остальных инструментов при локальном gap BTC.

Но глобальный статус полной готовности должен отражать, что не все обязательные инструменты синхронизированы.

## 12.2. Reconnection

Предусмотреть:

- Disconnect detection.
- Retry with exponential backoff + jitter.
- Защиту от одновременных дублирующих reconnect attempts.
- Повторный bootstrap после нового соединения.
- Обработку серверного shutdown.
- Повторную синхронизацию всех инструментов после разрыва общего WebSocket.

## 12.3. Graceful shutdown

При Ctrl+C:

1. Запретить новые reconnect attempts.
2. Прекратить live subscriptions.
3. Отменить scheduled tasks.
4. Закрыть WebSocket и HTTP channels.
5. Завершить обработку уже принятых callback по определённой политике.
6. Сформировать итоговый status.
7. Gracefully shutdown Netty EventLoopGroup.
8. Освободить ресурсы.

Shutdown должен быть идемпотентным и иметь timeout.

Не вызывать блокирующее ожидание shutdown из самого EventLoop.

---

# 13. Метрики и диагностика

Создать локальные metrics без внешних сервисов.

Для каждого инструмента:

| Метрика | Назначение |
|---|---|
| `receivedFrames` | Полученные WebSocket frames |
| `depthUpdates` | Обработанные изменения книги |
| `lastUpdateId` | Текущий sequence |
| `snapshotAttempts` | Попытки bootstrap |
| `recoveryCount` | Количество recovery |
| `sequenceGaps` | Пропуски sequence |
| `invalidMessages` | Ошибки формата |
| `bestBid` / `bestAsk` | Текущие лучшие цены |
| `spreadTicks` | Спред |
| `bookReady` | Готовность инструмента |
| `shadowDecisions` | Количество расчётов стратегии |
| `lastReceiveAge` | Возраст последнего сетевого сообщения |

Для приложения:

- Connection status.
- Reconnect attempts.
- EventLoop processing latency.
- Longest observed handler duration.
- Heap usage.
- Received messages/s.
- Shutdown status.

Не логировать каждое рыночное событие на уровне INFO.

Использовать периодический агрегированный status, например раз в пять секунд.

Не формировать полные historical snapshots на каждом событии ради метрик.

Чётко разделять:

- Exchange event timestamp.
- Local receive timestamp.
- Local processing latency.

Не объявлять разность exchange timestamp и local timestamp точной network latency без синхронизации часов.

---

# 14. CLI и запуск

Создать понятную точку входа, например:

`TradingEngineMain`

Поддержать параметры:

```text
--mode=fixture
--venue=binance-spot
--symbols=BTCUSDT,ETHUSDT,SOLUSDT
```

И:

```text
--mode=live
--venue=binance-spot
--symbols=BTCUSDT,ETHUSDT,SOLUSDT
```

Точную Gradle-команду определить после inspection.

Например, если приложение расположено в `trading-system` и настроен application plugin, возможен запуск через соответствующую задачу `run`.

Не фиксировать несуществующую Gradle task в README.

При запуске выводить:

```text
Trading Engine — LLT-025.1
Mode: LIVE_READ_ONLY
Venue: BINANCE_SPOT
Symbols: BTCUSDT, ETHUSDT, SOLUSDT
Netty owner event loops: 1
Real order entry: DISABLED
```

После синхронизации:

```text
BTCUSDT | SYNCED | bid=... | ask=... | spread=...
ETHUSDT | SYNCED | bid=... | ask=... | spread=...
SOLUSDT | SYNCED | bid=... | ask=... | spread=...
```

Если LIVE feed недоступен, показать понятную причину и перейти в контролируемое состояние. Не выдавать fixture data за live market data.

---

# 15. Обязательные тесты

Все функциональные тесты должны работать без интернета.

## 15.1. Netty tests

Проверить:

- WebSocket handshake.
- Combined stream decoding.
- Корректную обработку Ping/Pong.
- Close frame.
- Fragmented WebSocket messages, если применимо к выбранной pipeline.
- Reconnect.
- Bounded frames.
- Некорректный JSON.
- ByteBuf reference-count handling.

Использовать EmbeddedChannel или локальный тестовый WebSocket server.

## 15.2. Multi-instrument tests

Проверить:

- BTC update изменяет только BTC.
- ETH update изменяет только ETH.
- SOL update изменяет только SOL.
- Несколько инструментов обслуживаются одним owner EventLoop.
- MarketDataRouter не создаёт отдельные JVM или Thread на каждый символ.
- Неизвестный symbol не повреждает существующие contexts.
- Одинаковый symbol не создаёт дублированное mutable state.

## 15.3. Order Book tests

Проверить:

- Bootstrap из snapshot.
- Применение diff depth.
- Замена quantity на уровне.
- Удаление уровня при quantity=0.
- Best bid/ask.
- Spread.
- Decimal precision.
- Разные tick sizes.
- Overflow.
- Некорректные quantities.

## 15.4. Sequence/recovery tests

Обязательные сценарии:

1. Нормальная синхронизация.
2. Старый update.
3. Duplicate update.
4. Overlapping update.
5. Sequence gap.
6. Snapshot слишком старый.
7. Snapshot response от старой generation.
8. Gap только на BTC.
9. Разрыв общего WebSocket.
10. Reconnect.
11. Buffer overflow.
12. Retry exhaustion.
13. Recovery до SYNCED.
14. Отсутствие strategy decisions во время desynchronization.

## 15.5. Ownership tests

Проверить:

- Все InstrumentContext mutations выполняются на owner EventLoop.
- Вызов mutation из чужого потока отклоняется или перенаправляется согласно контракту.
- Отсутствует конкурентная мутация книг.
- Нет blocking waits внутри EventLoop.
- Корректный shutdown.

## 15.6. Strategy tests

Проверить:

- Обновление L2 приводит к актуальному MarketSnapshot.
- Shadow quotes рассчитываются на согласованных данных.
- Несинхронизированный рынок не допускает actionable decisions.
- Реальный order-entry API не вызывается.
- Inventory не меняется от публичных market trades.
- Existing strategy calculations сохраняются.

---

# 16. Offline integration demo

Сделать воспроизводимый сценарий с тремя инструментами.

Пример:

```text
STARTING

Connecting fixture feed...

BTCUSDT: BUFFERING
ETHUSDT: BUFFERING
SOLUSDT: BUFFERING

REST snapshots delivered.

BTCUSDT: SYNCED
ETHUSDT: SYNCED
SOLUSDT: SYNCED

BTC depth update
ETH depth update
SOL depth update

BTC: shadow quote calculated
ETH: shadow quote calculated
SOL: shadow quote calculated

Injected BTC sequence gap.

BTCUSDT: RECOVERING
ETHUSDT: SYNCED
SOLUSDT: SYNCED

BTC snapshot/replay successful.

BTCUSDT: SYNCED

Graceful shutdown.

STOPPED
```

Demo должен проверять фактические состояния, а не просто печатать заранее написанные строки.

Предусмотреть assertions итоговых L2 и sequence state.

---

# 17. LIVE smoke test

Добавить отдельную задачу или CLI mode для ручного LIVE smoke test.

Она должна:

1. Подключиться к публичному Binance market-data endpoint.
2. Получить updates по нескольким symbols.
3. Синхронизировать snapshots.
4. Показать корректные best bid/ask.
5. Проработать заданное время.
6. Завершиться корректно.

LIVE smoke test не должен быть обязательным для `clean build`, поскольку доступность внешнего интернета и Binance не гарантирована.

Если сеть недоступна — честно отразить это в отчёте.

Не утверждать, что реальное подключение прошло успешно, если проверить его не удалось.

---

# 18. Regression и verification

После реализации выполнить:

- Компиляцию всего проекта.
- Полный `clean build`.
- Новые Netty tests.
- Multi-instrument tests.
- Snapshot/recovery tests.
- Existing simulation tests.
- Existing risk/gateway tests.
- R1–R4 replay/checksums.
- Offline integration demo.

Существующие лабораторные не должны сломаться.

По предыдущему отчёту baseline содержал 754 успешных test executions. Проверить фактическое текущее количество и объяснить изменения.

Не отключать тесты ради успешного build.

---

# 19. Ограничения производительности

Не проводить на этом этапе масштабный performance tuning.

Однако желательно добавить базовую диагностику стоимости Netty callbacks и L2 updates.

Особое внимание уделить тому, что **теперь один Netty EventLoop обслуживает и сеть, и Strategy**.

Если обработчик занимает длительное время, другие каналы на этом EventLoop также задерживаются.

Нужно собирать такие задержки для последующего анализа.

Не создавать дополнительные потоки для решения этой проблемы без подтверждённой необходимости.

Не использовать busy-spin idle strategy: начинаем с обычного Netty event-driven I/O.

---

# 20. Рекомендуемые новые классы

После inspection определить фактическую структуру. Возможные логические компоненты:

```text
runtime/
  TradingEngineMain
  TradingEngineRuntime
  TradingEngineConfiguration
  TradingEngineLifecycle

marketdata/
  MarketDataRouter
  InstrumentContext
  InstrumentRegistry
  InstrumentMetadata
  MarketSnapshot

marketdata/binance/
  BinanceWebSocketClient
  BinanceWebSocketHandler
  BinanceDepthDecoder
  BinanceSnapshotClient
  BinanceDepthSynchronizer
  BinanceConnectionManager

orderbook/
  L2OrderBook
  L2PriceLevel

strategy/
  ShadowStrategyAdapter
  ShadowDecision

diagnostics/
  TradingRuntimeMetrics
  InstrumentMetrics
  RuntimeStatusReporter
```

Это роли, а не обязательные новые классы.

Если существующие реализации подходят, использовать их.

Не создавать избыточное количество интерфейсов.

---

# 21. Документация

Создать README лабораторной.

Описать:

1. Архитектуру Netty EventLoop.
2. Почему выбран один owner thread.
3. Почему SPSC/MPSC пока отсутствуют.
4. Как несколько инструментов обслуживаются одним процессом.
5. Различие L2 и L3.
6. Binance diff depth protocol.
7. Snapshot bootstrap.
8. Sequence gap/recovery.
9. Fixed-point price representation.
10. State lifecycle.
11. Reconnect/shutdown.
12. Конфигурацию.
13. Запуск offline и LIVE.
14. Результаты tests.
15. Известные ограничения и что будет следующим этапом.

Особенно важно объяснить:

**Почему отдельный Symbol/InstrumentContext не требует отдельной JVM или Java Thread.**

---

# 22. Порядок реализации

## Phase 1 — Inspection

Изучить проект, Gradle, существующие компоненты и определить минимальную архитектуру.

## Phase 2 — Runtime Skeleton

Реализовать application lifecycle, Netty EventLoop и конфигурацию инструментов.

## Phase 3 — Binance WebSocket

Подключение к публичному market-data endpoint, combined subscription, decoding, routing.

## Phase 4 — L2 Book + Metadata

Реализовать L2 storage и корректный fixed-point representation.

## Phase 5 — Snapshot / Recovery

Реализовать bootstrap и sequence validation по официальному контракту Binance.

## Phase 6 — Strategy Shadow Mode

Подключить существующую MarketMakingStrategy через L2-compatible market snapshot.

## Phase 7 — Offline Fixtures / Tests

Добавить воспроизводимые тесты и полноценный offline integration demo.

## Phase 8 — Verification

Выполнить полный clean build, replay regressions и при доступной сети LIVE smoke test.

## Phase 9 — Documentation

Подготовить README и финальный технический отчёт.

Не заканчивать работу после реализации только Netty connection.

---

# 23. Финальный отчёт Codex

В ответе по завершении предоставить:

1. Актуальную Gradle/module architecture.
2. Список созданных и изменённых классов.
3. Как реализован единственный owner EventLoop.
4. Как маршрутизируются события нескольких инструментов.
5. Как реализованы L2 Book, snapshot bootstrap и recovery.
6. Как strategy работает в shadow mode.
7. Как обеспечен read-only режим без реальных заявок.
8. Какие ограничения Binance учтены.
9. Какие ошибки/reconnect scenarios протестированы.
10. Результат offline integration demo.
11. Результат LIVE smoke test или точное объяснение, почему он не выполнен.
12. Результаты clean build и regression tests.
13. Итоговые ограничения по производительности.
14. Какие изменения потребуются для подключения другого venue.

---

# 24. Критерии приёмки LLT-025.1

Лабораторная считается завершённой при выполнении всех условий:

**Architecture**

- Одна JVM для Trading Engine.
- Один Netty owner EventLoop.
- Multi-instrument routing.
- Нет обязательных SPSC/MPSC.
- Нет отдельного сервиса на каждый symbol.
- Нет blocking I/O в EventLoop.

**Market Data**

- Настоящий Binance WebSocket adapter.
- Несколько symbols на одном соединении.
- L2 Order Books на каждый инструмент.
- Fixed-point prices/quantities.
- Snapshot + incremental synchronization.
- Sequence gap detection.
- Bounded recovery.

**Correctness**

- Нет смешивания состояния разных инструментов.
- Нет фиктивной L3-реконструкции из L2.
- Нет фиктивных live fills.
- Нет double application updates.
- Нет silent corruption при потере sequence.
- Shadow Strategy работает только на согласованных market snapshots.

**Reliability**

- Reconnect.
- TLS verification.
- Ping/Pong.
- Safe shutdown.
- Bounded buffers.
- Отсутствие неконтролируемых ByteBuf leaks.

**Testing**

- Полный clean build PASS.
- Все существующие regression tests PASS.
- Новые тесты PASS.
- Offline integration demo PASS.
- LIVE smoke test выполнен, если внешняя сеть доступна.

---

# 25. Важные запреты

Не выполнять следующие действия:

- Не переписывать существующий Trading Engine с нуля.
- Не дублировать MarketMakingStrategy.
- Не заменять существующий Matching Engine новой реализацией.
- Не поднимать отдельный сервис для BTC, ETH или SOL.
- Не создавать собственный Thread на каждый инструмент.
- Не добавлять SPSC/MPSC без необходимости.
- Не делать синхронные REST-запросы из Netty EventLoop.
- Не использовать `double` для trading prices.
- Не выдавать Binance L2 за L3.
- Не добавлять реальные торговые API.
- Не запрашивать API keys.
- Не отправлять реальные заявки.
- Не отключать TLS verification.
- Не игнорировать sequence gaps.
- Не скрывать ошибки recovery.
- Не отключать существующие проверки.
- Не запускать JMH в рамках этой лабораторной.
- Не менять Roadmap v1.0.

**Главная задача — создать корректный Netty-based multi-instrument runtime, а не сразу оптимизированную production HFT-платформу.**

---

# 26. Источники протокола

Использовать официальную документацию:

- Binance Spot WebSocket Streams:  
  https://github.com/binance/binance-spot-api-docs/blob/master/web-socket-streams.md
- Binance market-data-only endpoints:  
  https://github.com/binance/binance-spot-api-docs/blob/master/faqs/market_data_only.md
- Binance Spot REST API:  
  https://github.com/binance/binance-spot-api-docs/blob/master/rest-api.md
- Netty:  
  https://netty.io/

Перед реализацией перепроверить актуальные лимиты и правила синхронизации в официальной документации.

---

# 27. Итоговая цель

Результатом LLT-025.1 должно быть работающее Java 21 приложение:

```text
Binance Live WebSocket
         |
     Netty 4.2
         |
  One EventLoop
         |
  MarketDataRouter
         |
 +-------+-------+-------+
 |       |       |       |
BTC     ETH     SOL    ...N
 |       |       |
L2      L2      L2
 |       |       |
Strategy Shadow Decisions
         |
   Runtime Metrics
```

Один процесс, одна точка входа, несколько инструментов, корректная синхронизация рыночных данных и управляемый жизненный цикл.

Начать с inspection существующей архитектуры. Затем реализовать приложение, все необходимые tests, offline demo и документацию.

Не останавливаться на каркасе. Довести LLT-025.1 до рабочего запуска и полного clean build.
