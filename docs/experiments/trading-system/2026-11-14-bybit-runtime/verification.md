# Bybit adapter verification — 14 ноября 2026

Добавлен public BYBIT_SPOT L2 adapter, выбранный через startup config.
Coinbase L3 и Binance L2 сохранены, в процессе одна venue/один owner.

## Проверка

Финальная команда:

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\corretto-21.0.4'
.\gradlew.bat clean build :trading-system:simulationDemo :trading-system:installDist --console=plain
```

Полный build log: [clean-build.log](clean-build.log).
**BUILD SUCCESSFUL in 1m39s, 84 tasks executed.**
[test-totals.json](test-totals.json): **865 tests, failures/errors/skipped0**.
System224 (153 main +71 performance correctness), labs631, memory-layout10.
JUnit XML сохранены в tests/; Netty paranoid LEAK reports0.
Все verifyIsolation/verifySbeDependencies PASS. Новые14 Bybit tests и2 PaperSession regression tests:
exact REST/WS anchor, seq jumps, future snapshot wait, mismatch, u=1+metadata refresh,
local gap/recovery, late generation, duplicate/older freshness, SET/delete, atomic invalid
updates, overflow, retry/first-frame deadline, owner, subscription rejection, strict JSON,
metadata/topic/scale checks, public-only protocol и heartbeat settings.

Existing TradingApplicationTest расширен до3 venues ×2 matching policies ×2 repeats:
S1–S5, oracleAgrees=true, exact immutable Report equality, final reserved0/unresolved[].
Общий PaperSession получил regression tests для initial empty bootstrap (без лишнего reset)
и scale change (halt вместо переинтерпретации старых orders/accounting).

## Live evidence

- [LIVE_SHADOW](live-shadow.log): настоящий Bybit WSS+REST, BTCUSDT/ETHUSDT SYNCED,
  ACTIVE, непрерывные обновления и shadow quotes, штатный STOPPED, exit0.
- [LIVE_PAPER](live-paper.log): настоящий рынок, SIMULATED quote New/ACK/Cancel lifecycle,
  ACTIVE, после shutdown cash100000 USDT, positions0, reserved0, unresolved[], oracleAgrees=true.
- Fills0: quotes пассивные. Fees0/slippage0, MARKETABLE_ONLY не менялась ради fills/PnL.
- [Первый diagnostic paper run](live-paper-bootstrap-diagnostic.log) выявил bootstrap gate bug:
  books SYNCED, но quotes были заблокированы. Этот лог сохранён, дефект исправлен и проверен
  отдельным regression test и новым live run. Первый run не считается доказательством working quotes.

Все live runs явные, без fallback на fixtures и без API keys.
Bybit endpoints отдавали полный REST body, subscription принималась, snapshot anchors
найдены. Это локальное наблюдение на этой машине; не доказательство устранения прежней
проблемы с Binance REST или наличия Coinbase Exchange credentials.

## Standalone distribution

После final clean build установленный `trading-system.bat` отдельно запущен для Bybit
FIXTURE_PAPER FIFO и PRO_RATA: S1–S5 PASS, oracleAgrees=true, final reserved0/unresolved[].
Ещё один **30s LIVE_PAPER** из установленного distribution — exit0, quotes и orderly shutdown.
[Exit codes](standalone-exit-codes.json), [live totals](live-results.json),
[standalone live log](standalone-live-paper.log), fixture-fifo.log / fixture-pro-rata.log.

## R1–R4

В полном clean build выполняется прежний SimulationDemo,10000 steps на scenario.
Фактически сохранены прежние hashes, exact replay/oracles PASS:

- R1 `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038`
- R2 `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e`
- R3 `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca`
- R4 `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad`

Каждый scenario:102 fills, position−100, cash2003132, MTM3132; R1/R2 events42506, R3/R4 events42529. Результат подтверждён clean-build.log. Benchmark/JMH не запускались.

## Ограничения

Bybit — агрегированный public Spot L2; full snapshot возвращает максимум10000 price levels
на сторону, RPI не включены. За initial snapshot range полнота не гарантируется.
Paper execution остаётся моделью наблюдаемой ликвидности; нет реальной queue position,
passive touch-fill, fees, borrow или claims о прибыльности. Persisted paper account restart
не добавлялся. При изменении scales работающей paper session требуется explicit account
restart/authority, автоматического переноса ticks/cash нет.

[Архитектура, конфиг и точные protocol rules](README.md).
