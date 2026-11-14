# LLT-025.1 — verification, 13 ноября 2026

Проверены финальные sources из [sources.sha256](sources.sha256), Java21 Corretto21.0.4,
Windows11. [Java version](java-version.txt). Новых performance measurements и JMH не было.

## Полная сборка

```powershell
.\gradlew.bat clean build :trading-system:simulationDemo :trading-system:installDist --console=plain
```

**BUILD SUCCESSFUL**, 1m31s, 82 actionable tasks, все выполнены.
[Полный log](clean-build.log). `verifyIsolation` обоих modules и `verifySbeDependencies`
прошли. Существующие deprecated API warnings в labs сохранены.

| Модуль | Test executions | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| memory-layout-lab | 10 | 0 | 0 | 0 |
| trading-labs | 631 | 0 | 0 | 0 |
| trading-system, включая performance correctness tests | 130 | 0 | 0 | 0 |
| Всего | **771** | **0** | **0** | **0** |

[Totals по suites/tasks](test-totals.json). Из них17 новых tests: TradingEngineTest14 и
RuntimeQueuesTest3. [Runtime XML](tests/TEST-org.hft.simulation.TradingEngineTest.xml),
[queues XML](tests/TEST-org.hft.simulation.RuntimeQueuesTest.xml).

Coverage новых tests: ownership rejection до mutation; safe startup; explicit authorization;
реальные matching fills и duplicate execution dedup; feed gap и recovery; pending/UNKNOWN
retention; outbound definitely-not-sent; kill; loss incidents обоих ingress channels;
stale recovery response и in-flight deliveries перед authority; journal exact roundtrip,
changed inputs/outcomes, CRC/torn tail; bounded unresolved shutdown и real runtime restart;
реальные owner/exchange/journal threads; SPSC и3-producer MPSC FIFO/payload publication
через многократный wraparound. Существующие suites не заменялись и не отключались.

## Прежние R1–R4

Каждый replay выполнил10000steps и exact replay/oracles. Все четыре SHA-256 совпали
с [предыдущим committed-source report](../2026-11-13-final-a325552b/report.md).

| Replay | SHA-256 |
|---|---|
| R1 FIFO, faults=false | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 PRO_RATA, faults=false | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 FIFO, faults=true | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 PRO_RATA, faults=true | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

## Установленное приложение

Запущен Windows launcher из `trading-system/build/install/trading-system/bin` напрямую,
без Gradle и performance source sets. Directory lib содержит только
`trading-system-1.0-SNAPSHOT.jar`; main runtime зависит только от JDK.

Первый запуск, с absolute `--journal=<этот каталог>/demo.llt`, прошёл:

1. STARTING → RECOVERING с закрытым risk gate.
2. Seed market от существующего exchange; market synchronization и own reconciliation.
3. Отдельная authorization → ACTIVE.
4. Strategy → Risk/Gateway → outbound SPSC → existing MatchingEngine → executions SPSC.
5. Намеренно пропущен один настоящий ITCH packet, следующий sequence выявил gap → DEGRADED.
6. Archive recovery + own reconciliation → RECOVERING, explicit authorization → ACTIVE.
7. STOPPING, cancel/ack draining → STOPPED.
8. Independent exchange/client L3/accounting/risk audit и full journal replay — PASS.

| Результат demo | Значение |
|---|---:|
| Engine events | 30 |
| Position | 4 shares |
| Cash | −79984 half-tick×share |
| Fills | 1 |
| Outstanding risk notional | 0 |
| Execution journal entries | 19 |
| Unresolved | [] |
| Неконтролируемые market/execution overflows | 0 / 0 |

Преднамеренный feed packet drop — fault injection; он обнаружен и восстановлен,
не включается в счётчики queue overflow.

[Demo stdout](demo.log), [записанная история](demo.llt), [отдельный CLI replay](replay.log).
Полный replay checksum:
`2e9286c54cc40572679cea60c0f01d962382aaa3510ffc8d38572200bd8b7ba7`.

Отдельный процесс запущен с `--resume=<demo.llt> --journal=<restarted.llt>`.
Он восстановил прежний client/exchange, снова вошёл в RECOVERING, выполнил reconciliation,
получил отдельную authorization и корректно остановился. Position/cash/fills сохранились:
4/−79984/1. OutstandingNotional0, unresolved=[], обе queue overflow counters0.
Всего48events в новом journal, включая весь прежний prefix; execution journal entries33.
[Restart stdout](restart.log), [история](restarted.llt), [CLI replay](restart-replay.log).
Checksum restart replay:
`af04e47994a651ff2d7608d44405f683f52c39263b82f8b16deb07f348b3bb4e`.

Это результаты этих записанных запусков, а не обещание одинакового межпоточного order
для любых live runs. Каждый конкретный order фиксируется journal и точно воспроизводится.
Нормальный demo завершился без зависаний; отдельный test сохраняет UNKNOWN/pending при
shutdown deadline, подтверждает их сохранение при restart и exception из close().

## Границы утверждений

Bounded queues и fail-closed overflow policies проверены вместе с reducer contracts;
stress tests не доказывают все возможные JMM schedules. Отдельный filesystem-stall/OS-crash
chaos campaign не проводился. Journal не fsync-before-send и не даёт exactly-once durability;
unclean live resume запрещён. Recovery/history memory budget, real transport, authentication,
multi-instrument ownership и latency/throughput targets остаются вне этого milestone.

Полная [архитектура и ограничения](README.md). Следующий этап не начинался.
