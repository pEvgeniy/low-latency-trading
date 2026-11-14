# LLT-025.2 verification — 14 ноября 2026

**Offline implementation/tests PASS. Authenticated Coinbase LIVE остаётся непроверенным:
Exchange credentials пока отсутствуют. Весь milestone не объявляется live-validated.**

## Build / regression

Java: Amazon Corretto 21.0.4. Gradle Wrapper, Windows, стандартный Java21 toolchain.

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\corretto-21.0.4'
.\gradlew.bat clean build :trading-system:simulationDemo :trading-system:installDist --console=plain
```

[Полный лог](clean-build.log): BUILD SUCCESSFUL in 1m34s, 84 tasks executed.
[Все suites](test-totals.json): **849 tests, 0 failures, 0 errors, 0 skipped**.
System main137 + performance correctness71 =208; labs631; memory-layout10.
До этого шага было812: добавлено37 tests, ничего не отключено.
Netty leak detector paranoid в system tests: LEAK reports0.
verifyIsolation обоих модулей и verifySbeDependencies PASS. Benchmarks/JMH не запускались.

| Новая suite | Tests | Что проверяет |
|---|---:|---|
| PaperSessionTest | 18 | BUY/SELL, displayed partials, level walk/limit protection, consumption, shared risk/cash, duplicate, stale/empty book, gap/reset, unknown, cancel/fill race, journal replay, ownership, bounded dispatch, critical overflow, unresolved shutdown |
| TradingApplicationTest | 4 | Обе venue × обе allocation policies × повторный запуск; exact Report equality; configured subset; dangerous config rejection; modes |
| CoinbaseL3BookTest | 5 | received/non-resting done/change, maker match, size/price modification, atomic invalid events, full-match→done |
| CoinbaseSynchronizationTest | 7 | Buffered snapshot replay, duplicate sequence/freshness, local gap/recovery, late generation, owner, public match separation, auth reject/redaction, malformed events, chunked build |
| CoinbaseMarketDataCredentialsTest | 3 | HMAC independent golden vector, fresh reconnect signature, missing/invalid credentials/redaction |

JUnit XML сохранены в [tests](tests). Прежние LLT-025.1 Netty tests, queued runtime/restart
и Stage6 simulation/performance correctness suites также выполнены полным build.
Изменения QuoteManager обратно совместимы: старый constructor использует tick/lot value1,
сохраняя прежние integer-tick semantics. Для multi-instrument добавлены symbol-scoped
own-order checks и exact money conversion; locks/checks risk/tracker не удалялись.

## R1–R4: exact replay и authority verification

10000 steps в каждом scenario, прежние hashes сохранены:

| Scenario | Policy/faults | SHA-256 |
|---|---|---|
| R1 | FIFO / false | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | PRO_RATA / false | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | FIFO / true | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | PRO_RATA / true | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

Каждый:102 fills, position−100, cash2003132, MTM3132, exact replay/oracles PASS.
R1/R2 events42506, R3/R4 events42529. Эти значения исторической integer-tick simulation
не интерпретируются как реальные Coinbase USD результаты.

Новые fixture application runs повторяются детерминированно: immutable market state,
Coinbase external-UUID checksums, paper states, logical sequences, checkpoints и финальный
Report совпадают полностью. Отдельно replay ExecutionJournal воспроизводит OwnOrders.
Unknown reservations сохраняются до simulator authority; reset(false) не возобновляет
торговлю; critical incomplete event history не маскируется order-only reconciliation.

## Standalone distribution и S1–S5

Четыре independent JVM запуска из `build/install/trading-system/bin/trading-system.bat`:
Coinbase/Binance × FIFO/PRO_RATA. Exit0, fixtureAssertions=true, oracleAgrees=true,
финальные reservations0, unresolved[].
[Exit codes](demo-exit-codes.json), [машинные checkpoint totals](scenario-results.json).
Полные order states на каждом checkpoint — в `*-demo.log`.
Сохранённый `--mode=simulation` также exit0: legacy-simulation.log / .llt, unresolved[].

Coinbase toy fixtures: обе allocation policies дают одну и ту же следующую траекторию.
Один lot=.01 base, значения cash/PnL в USD; prices в fixtures учебные, не настоящие BTC prices.

| Checkpoint | BTC / ETH base position | Cash | Reserved | MTM PnL | Подтверждение |
|---|---|---:|---:|---:|---|
| S1 stable | 0 / 0 |100000|40.0200|0|4 working SIMULATED quotes |
| S2 marketable BUY | .02 / 0 |99997.998|0|−.0010|ACK + fill; duplicate ignored |
| S3 partial + cancel | .04 / 0 |99995.996|0|−.0020|Cum2/Leaves3 → cancel ACK; no outstanding risk |
| S4 adverse move | .04 / 0 |99995.996|0|−.0420|mid falls, both prior BUY markouts adverse |
| S5 gap/kill | .04 / 0 |99995.996|0|−.0420|readiness closed, simulator confirms local cancels |
| S5 recovery/reset/unknown | .04 / 0 |99995.996|0|−.0420|fresh bridge, authorized reset, UNKNOWN reserved until authority then confirmed cancel |

S1 open orders являются ожидаемыми working obligations; в final unresolved[] после
настоящих local cancel ACK. Gap первого instrument не повреждает market book второго.
Cash oracle независимо суммирует unique priced execution values, сравнивает позиции Risk
и cash каждого existing StrategyLedger после точного tick/lot conversion.

Binance использует собственные protocol fixtures/scales, а не синтетический L3.
S4 также обязательно проверяет падение MTM на реальном decoder path. Recovery затем
возвращает fixture market к своему canonical состоянию. Итог cash99995.9992 USDT,
positionBTC=.04, ETH=0, simulated fills2, reserved0, unresolved[].
USD и USDT результаты не складываются и не сравниваются как одна валюта.

## Реальный Coinbase smoke

До добавления authentication выполнен настоящий WSS + HTTPS запуск:
[raw unauthenticated smoke](live-unauthenticated.log).
TLS, GET metadata и WSS handshake состоялись. Сам сервер ответил:
`level2, level3, and full channels now require authentication`.
Подписка не принята, L3 books не SYNCED, strategy/executions не активированы.
Это реальный отрицательный результат, без fallback на fixtures.

После ответа пользователь разрешил market-data key, сохранив запрет order-entry.
Добавлен Exchange HMAC subscription signer; offline tests проверяют exact signature и
reconnect timestamp. Credentials в текущем окружении отсутствуют, пользователь подтвердил,
что ключа ещё нет. [Текущий standalone запуск без credentials](live-missing-credentials.log):
exit1 с именем отсутствующей переменной, до network subscription.
Успешный authenticated LIVE_SHADOW/LIVE_PAPER **не заявляется**.

Помимо auth rejection, ранее наблюдались partial REST responses/timeouts на этой машине;
compact per-product metadata смогла завершиться. Корневая причина large-response stalls
не установлена. Локальные TLS/HTTP/WSS regression tests PASS, но это не доказывает
совместимость полного authenticated Coinbase bootstrap в текущей сети.

## Ограничения приёмки

- Запущенный default offline application работает; оба venue adapters выбираются config.
- LIVE transport и market-data auth реализованы, но без ключа реальная L3 синхронизация
  и LIVE_PAPER end-to-end остаются непроверенными. Нужен Exchange key с View permission.
- MARKETABLE_ONLY — observed-liquidity model с консервативным lifetime consumption;
  passive fills, exchange latency, queue position, hidden liquidity и borrow не моделируются.
- Fees/slippage=0 явно; ненулевые settings отклоняются. Simulated PnL не является доходностью.
- Initial positions только0; существующая бухгалтерия не имела average-entry/realized-PnL model.
- Paper state in-memory; восстановление live paper account между процессами не реализовано.
  Unresolved shutdown сохраняется в явном отчёте; legacy persisted runtime сохранён отдельно.
- Snapshot JSON parse bounded, но не incremental; chunked L3 installation не устраняет parse pause.
- Limits, ownership, fail-closed gates и все previous correctness checks включены.

Полная архитектура, policies и запуск — [README](README.md). Текущие исходники и артефакты
зафиксированы manifests; исторические manifests из предыдущих runs не переписывались.
