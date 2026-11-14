# Inspection и решения

Новое [ТЗ пользователя](specification.md) заменяет предыдущий threaded queue runtime.
Source inspection выполнен до изменений; состояние реализации видно из sources/tests и прежних reports.

| Область | Найдено | Решение |
|---|---|---|
| Gradle | settings включает trading-system, trading-labs, memory-layout-lab; application plugin уже есть в system | сохранить три независимых проекта |
| LLT-025.1 previous runtime | TradingEngine owner/exchange/journal threads, queue ports, v1 replay | сохранить explicit offline `--mode=simulation`; default entry переключить на Netty |
| LLT-024.1 | TradingSimulation/SimulatedTradingClient/SimulatedExchange, real system MatchingEngine, R1–R4 | сохранить implementations и tests; не генерировать Binance fills |
| LLT-024.2 | opt-in performance/performanceTest/performanceJmh; DIRECT/SPSC/Aeron tooling | сохранить correctness checks; не использовать benchmark loop для live |
| MarketMakingStrategy | InventoryAwareStrategy — pure integer evaluation MarketSnapshot/InventorySnapshot | ShadowStrategyAdapter использует именно её |
| QuoteManager/Risk/Gateway/tracker | управляют реальными simulated commitments, cumulative execution accounting, Cancel→Ack→New | оставить в offline; не создавать фиктивные reservations из live feed |
| L3 OrderBook/L2Projection | projection требует order IDs/FIFO исходной L3 | добавить отдельный aggregate-level L2OrderBook; L3 не менять |
| Существующий Netty | labs используют netty-transport4.2.20.Final для UDP/NIO ownership | версия совместима; WSS/HTTPS adapter нужен новый, без lab dependency |
| JSON | пригодной system main JSON library нет | добавить Jackson databind2.20.2 и bounded/strict parsing |
| Tests | JUnit Jupiter6.0.0 и system/performance/lab suites | сохранить существующий framework; новые offline tests на нём |

Networking additions: Netty BOM4.2.20.Final, codec-http, handler, resolver-dns. NIO transport,
HTTP/WebSocket, TLS и asynchronous DNS используют один application owner EventLoop.
Netty4.2.20 — [официальный bug-fix/security release](https://netty.io/news/2026/11/02/4-2-20-Final.html).
NioEventLoopGroup deprecated в4.2, но сохранён по явному ТЗ; не смешивается с additional groups per symbol.

Protocol сверялся с первоисточниками: [Binance streams](https://github.com/binance/binance-spot-api-docs/blob/master/web-socket-streams.md),
[market-data-only](https://github.com/binance/binance-spot-api-docs/blob/master/faqs/market_data_only.md),
[REST](https://github.com/binance/binance-spot-api-docs/blob/master/rest-api.md),
[Netty NIO API](https://netty.io/4.2/api/io/netty/channel/nio/NioEventLoopGroup.html).
Цена/quantity преобразуются по exchangeInfo filters; snapshot и stream intervals проверяются до readiness.

Main source set больше не JDK-only по прямому разрешению нового ТЗ. Domain book/strategy/risk
сохраняют прежние границы; Нет project dependencies/shared sources между system/labs.
Изменение Stage7 laboratory contract не меняет Roadmap v1.0. Архивные source snapshots,
raw results, checksums и journal v1 не переписываются.
