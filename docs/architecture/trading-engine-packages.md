# Trading Engine: packages по ответственности

Текущий main запускает LLT-025.2 `TradingApplication`:
[venue adapters / Coinbase L3 / paper architecture](../experiments/trading-system/2026-11-14-paper-runtime/README.md).
`engine` содержит application lifecycle/config; `marketdata.transport` — общий WSS/HTTPS;
`marketdata.binance`, `marketdata.coinbase`, `marketdata.bybit` — протоколы и reconstruction;
`paper` — simulated orders, execution policies, S1–S5. Mutable торговое состояние имеет
одного Netty owner. Strategy/QuoteManager/Risk/Gateway/tracker/accounting переиспользуются.

Описанный ниже queue/reducer/journal runtime сохранён для explicit offline simulation/legacy replay.
NettyTradingRuntime LLT-025.1 и его tests сохранены. Новые режимы не используют RuntimeSpsc/Mpsc.

14 ноября 2026. Перенос LLT-025.1 из общего simulation package по запросу пользователя.

| Package | Состав и ответственность |
|---|---|
| `org.hft.engine` | TradingEngine, EngineConfiguration, EngineLifecycle; внутренние EngineState/Event/Wire, EngineJournal, EngineAudit; read-only EngineReplay |
| `org.hft.engine.cli` | TradingEngineMain: CLI parsing, finite demo, shutdown hook |
| `org.hft.concurrent` | RuntimeSpsc и RuntimeMpsc: bounded message handoff, publication/reuse protocol |
| `org.hft.simulation` | Прежняя deterministic simulation, exchange/client, synthetic ITCH, accounting oracle; SimulationRuntimeAdapter для runtime integration |

Main class Gradle application: `org.hft.engine.cli.TradingEngineMain`.
Команда прежняя: `.\gradlew.bat :trading-system:run`.
Tests расположены в соответствующих `engine`, `concurrent` и `simulation` packages.

## Границы

EngineState, EngineEvent, EngineWire и EngineJournal оставлены в одном package, поскольку
journal/replay использует внутренние input/output records и тот же reducer. Они остаются
package-private. Отдельный journal subpackage потребовал бы раскрыть эти internals.
EngineReplay.inspect возвращает только immutable Summary для CLI, без mutable reducer.

Engine использует existing simulator через SimulationRuntimeAdapter.Client/Exchange.
Adapter владеет private client/exchange и предоставляет операции и immutable snapshots;
прямых getters для mutable L3/risk/gateway/quotes/tracker/matching engine нет.
SimulatedExchange сохраняет package-private constructor и mutable API. Public visibility
его контейнера и immutable delivery records нужна для сообщений через эту границу;
то же относится к SyntheticItch.Packet. I/O не получает клиентское trading state.

Queues не зависят от simulator/engine. CLI зависит от публичных engine API. Mutable trading
state, thread checks и lifecycle semantics сохранены. Новых modules/dependencies нет.

## Совместимость journal

Journal v1 уже содержал полные имена Java records/enums. После переноса writer продолжает
писать прежние schema identifiers; decoder использует явный allowlist их новых Java types.
Canonical runtime result также использует прежние schema type names. Общий canonical
serializer по умолчанию сохраняет прежнее поведение simulation; aliases задаёт только runtime.

Golden fixture `src/test/resources/org/hft/engine/legacy-runtime-v1.llt` скопирован из
сохранённого demo до переноса. Test проверяет checksum
`2e9286c54cc40572679cea60c0f01d962382aaa3510ffc8d38572200bd8b7ba7`, position4,
cash−79984 и byte-identical re-encoding. Архивные journals/reports/manifests не менялись.

Результаты финальных проверок: [package-refactor report](../experiments/trading-system/2026-11-14-runtime-packages/verification.md).
