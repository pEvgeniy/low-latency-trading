# Переиспользуемые компоненты

Оригинальные исходники перенесены сюда 12 ноября 2026 по запросу пользователя,
чтобы читать торговую систему в одном месте. Java packages сохранены.
Копий бизнес-логики нет. Старые tests и archived run/source snapshots не перемещались.

| Каталог | Прежнее место main sources | Роль |
|---|---|---|
| [orderbook](orderbook/org/hft/orderbook) | `trading-orderbook/src/main/java` | L3, immutable snapshots, L2 |
| [itch](itch/org/hft/experiments/itch) | `trading-labs/transport/itch/src/main/java` | MoldUDP64, ITCH, sequencing, recovery, A/B, session/bootstrap |
| [fix](fix/org/hft/experiments/fix) | `trading-labs/transport/fix/src/main/java` | OwnOrder, tracker, journal, FIX adapter |
| [ouch](ouch/org/hft/experiments/ouch) | `trading-labs/transport/ouch/src/main/java` | binary codec и native adapter |
| [risk](risk/org/hft/experiments/risk) | `trading-labs/risk/src/main/java` | atomic pre-trade reservation |
| [gateway](gateway/org/hft/experiments/gateway) | `trading-labs/gateway/src/main/java` | guarded sends, kill, queue, reconciliation/reset |
| [matching](matching/org/hft/experiments/matching) | `trading-labs/matching/src/main/java` | authoritative engine, FIFO/Pro-Rata, output adapters |
| [strategy](strategy/org/hft/experiments/strategy) | `trading-labs/strategy/src/main/java` | quotes, Cancel/Ack/New, accounting |

`MatchingExchange` и mock exchanges сохранены как fixtures прежних labs; новый E2E
использует `SimulatedExchange`, потому что прежний fixture синхронно обновляет
client projections и не имеет scheduler delivery boundary. Matching algorithm,
risk, tracker и strategy accounting при этом остаются прежними.

`trading-orderbook` компилирует только `orderbook`; старые lab source sets — только
свои component roots; `trading-simulation` компилирует семь остальных roots и harness.
Это позволяет сохранить изоляцию исторических classpaths и все прежние команды,
не возвращая разрозненные физические main directories.
