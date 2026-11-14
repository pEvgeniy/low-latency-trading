# LLT-025.1 — verification и незакрытая LIVE validation

14 ноября 2026, Java21 Corretto21.0.4, Windows11.
[Sources manifest](sources.sha256), [JVM](java-version.txt), [dependencies](dependencies.log).
Код, offline correctness и distribution проверены. **Полная лабораторная пока не принята:
внешний LIVE smoke не достиг synchronized books.** Это не скрывается успешным fixture demo.

## Clean build и regression

```powershell
.\gradlew.bat clean build :trading-system:simulationDemo :trading-system:installDist --console=plain
```

BUILD SUCCESSFUL,1m42s,84tasks/84executed. [Полный log](clean-build.log).

| Модуль | Executions | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| trading-system, main tests100 + performance correctness71 | 171 | 0 | 0 | 0 |
| trading-labs | 631 | 0 | 0 | 0 |
| memory-layout-lab | 10 | 0 | 0 | 0 |
| Всего | **812** | **0** | **0** | **0** |

[Полные totals по suites](test-totals.json). Относительно исходного отчёта754 добавились
18 tests предыдущего runtime/package refactor и40 нового Netty/L2 runtime. Ни один прежний
test не отключён. verifyIsolation обоих modules и verifySbeDependencies прошли.
Benchmarks/JMH не запускались. Deprecated warnings в прежних labs остаются.

Новые suites:

| Suite | Tests | Что проверяет |
|---|---:|---|
| [L2OrderBookTest](tests/TEST-org.hft.orderbook.L2OrderBookTest.xml) | 6 | SET/delete, best prices, atomicity обеих сторон, capacity, detached view, precision/overflow |
| [BinanceDepthDecoderTest](tests/TEST-org.hft.marketdata.binance.BinanceDepthDecoderTest.xml) | 4 | combined streams/metadata, mismatch/unknown, malformed/trailing JSON, bounds/decimals/intervals |
| [DepthSynchronizationTest](tests/TEST-org.hft.marketdata.DepthSynchronizationTest.xml) | 15 | one owner, isolation, old/duplicate/overlap, gap/recovery, generations, disconnect/reconnect, buffer bounds, retry/bridge timeout, stale, candidate invalidation, bounded replay fairness |
| [BinanceWebSocketTest](tests/TEST-org.hft.marketdata.binance.BinanceWebSocketTest.xml) | 5 | настоящий client handshake, wire Ping/Pong, close, fragmentation, oversize/binary/malformed, refCounts |
| [BinanceNetworkClientTest](tests/TEST-org.hft.marketdata.binance.BinanceNetworkClientTest.xml) | 6 | реальные loopback WSS/HTTP pipelines, reconnect/backoff, response bound/timeout,429 Retry-After, trusted TLS64KB |
| [NettyTradingRuntimeTest](tests/TEST-org.hft.engine.NettyTradingRuntimeTest.xml) | 4 | deterministic fixture run, configured subset, safe config, equivalence существующей strategy |

Все функциональные tests offline. TLS test генерирует временный local certificate через JDK
keytool вне EventLoop и доверяет именно ему с hostname verification; private key остаётся в
temporary test directory, не добавляется в repo. Client/server loopback channels обслуживаются
одним test group. Paranoid Netty leak detection включён в system tests; `LEAK:` reports0,
explicit frame refCount assertions прошли. Это свидетельство проверенных путей, не формальное
доказательство отсутствия утечек во всех возможных schedules.

R1–R4:10000steps каждый, exact replay/oracles PASS, прежние hashes:

| Replay | SHA-256 |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

## Установленное приложение: offline

Запускался launcher `trading-system/build/install/trading-system/bin/trading-system.bat`
напрямую, без Gradle runtime. Runtime libs содержат Netty4.2.20.Final/Jackson2.20.2 и system
jar; lab jars/performance tooling не включены. [Stdout](offline-demo.log).
На Windows NIO Selector требует OS loopback permission даже без внешней сети; запуск внутри
сетевого sandbox отказал при создании selector, запуск с теми же permissions, что build, прошёл.

Фактические checkpoints, полученные из state, а не заранее напечатанные строки:

1. Три contexts BUFFERING/SNAPSHOT_REQUESTED.
2. Все SYNCED, seq101; SHADOW bid/ask рассчитаны.
3. Независимые updates seq102 с проверкой неизменности peer books.
4. Gap первого configured symbol BTC: readiness/quotes закрыты; ETH/SOL продолжают seq103.
5. Recovery snapshot105 + bridge106, все снова SYNCED; exact final L2 и IDs проверены.
6. Graceful shutdown, STOPPED, late quotes подавлены.

| Symbol | Final ID | Bid | Ask | Mid | SHADOW до stop | Recovery/gaps |
|---|---:|---:|---:|---:|---|---|
| BTCUSDT |106|100|100.02|100.01|99.99 /100.03|1 /1|
| ETHUSDT |103|10|10.2|10.1|9.9 /10.3|0 /0|
| SOLUSDT |103|1|1.002|1.001|0.999 /1.003|0 /0|

Это toy fixtures, не текущие цены Binance.10decoded frames,9committed market applications,
по3shadow evaluations на symbol. Books checksum:
`eea459784dbf45c7952773b75a4a12ee523f4b26340c8bc20447c911350f75c3`.
Два fresh runtime в test дают идентичные books/checksum, timestamps/callback timings не входят
в этот book hash. Последовательности и readiness отдельно проверяются assertions.

Прежний explicit `--mode=simulation` также запущен из distribution:
[stdout](offline-simulation.log), [journal](offline-simulation.llt).
Существующий MatchingEngine создал настоящий simulated fill: position4,cash−79984,fills1,
outstandingNotional0,unresolved=[],30events; replay/journal PASS, checksum
`2e9286c54cc40572679cea60c0f01d962382aaa3510ffc8d38572200bd8b7ba7`.

## LIVE smoke: выполнен, НЕ PASS

Проверялся настоящий публичный WSS/HTTPS transport, не fixtures. Финальный установленный
launcher запускался с `--mode=live --duration-seconds=60`; [log](live-final.log).
Пользователь сообщил о переключении VPN. После этого выполнен ещё один fresh-process60s run:
[после сообщения о VPN](live-after-vpn.log), результат снова неуспешный.

Наблюдаемые факты последнего run:

- TLS и WSS handshake прошли с включённым hostname/certificate verification.
- GET exchangeInfo завершился, metadata трёх symbols валидна.
- Получены30настоящих depth frames, parser invalid0; они буферизовались по symbols.
- Snapshot HTTP connections устанавливались; у части TLS/request write завершались успешно,
  но получалось только начало response, например16384/25071decoded bytes, без complete body.
- Snapshot/bridge deadlines не позволили объявить SYNCED. Все lastUpdateId остались0,
  bookReady=false, shadowCount0. Ни одной фиктивной quote/fill/position не опубликовано.
- Retry exhaustion и read-idle detection с bounded reconnect наблюдались; один reconnect.
  В конце19HTTP starts,1complete(metadata),15failures,остальные отменены shutdown.
- Процесс завершился за заданный bounded run, stateSTOPPED и nonzero CLI exit с
  `LIVE smoke did not finish synchronized`. Graceful shutdown не выдаётся за LIVE success.

Отдельный REST probe через PowerShell вернул HTTP200/64047bytes. Поэтому нельзя утверждать,
что весь endpoint или интернет полностью недоступен. Локальный verified-TLS test одновременно
передаёт WebSocket data и несколько complete HTTP responses>64KB на одном EventLoop.
Это сужает диагностику, но не доказывает внешний root cause. Переключение VPN — возможный
фактор по сообщению пользователя, причинная связь не установлена.

Ранние diagnostic runs сохранены рядом. TLS1.2-only и startup-resolved DNS не устранили
stall; эти временные ограничения не оставлены в финальном коде. Финальный runtime использует
обычный JDK TLS negotiation с verification и asynchronous Netty DNS.

**Осталось:** добиться устойчивых complete snapshots и SYNCED всех symbols на реальном
соединении, затем повторить успешный LIVE smoke. До этого внешний LIVE acceptance открыт.
Нельзя назвать лабораторную полностью завершённой только на основании offline PASS.

## Архитектурные/measurement ограничения

- Один owner означает, что дорогие callbacks задерживают peers. TreeMap copies — correctness
  baseline; измерения latency/throughput и масштабная оптимизация не проводились.
- Duration buckets/max охватывают market frame parsing/routing/L2/strategy callback;
  scheduling lag показывает задержки owner, но это не полный профиль TLS/HTTP/GC и не network latency.
- Snapshot-limited depth не доказывает полноту всех уровней биржи. Symbol metadata фиксирована
  для connection/runtime bootstrap; динамическое изменение filters требует отдельной политики.
- Pacing ограничен этим процессом. Общий IP budget, длительные bans, DNS/venue changes и
  внешняя VPN infrastructure не объявляются решёнными. Bounds могут давать controlled failure.
- Для другого venue потребуются adapter/metadata/sync semantics; L2 и existing strategy можно
  переиспользовать. Реальная торговля и общий account-risk orchestration — отдельная задача.
- Проверка прежнего artifact manifest:12/14 byte hashes совпали; README.md и verification.md
  различаются только CRLF/LF, после LF normalization их SHA-256 совпадает с прежним manifest.
  Старые files/manifests не исправлялись и не перехешировались этой задачей;
  [результат проверки](historical-artifact-check.json). Roadmap v1.0 не менялся, следующий этап не начат.
