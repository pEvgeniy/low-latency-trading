# Очистка runtime API — 12 ноября 2026

Изменены 13 Java files только в trading-system. Учебные implementations,
tests и build scripts trading-labs этой задачей не менялись.

## Что убрано

27 методов/forwarding constructors; полный список — [removed-methods.csv](removed-methods.csv),
точный diff — [cleanup.patch](cleanup.patch).

- MatchingEngine: неиспользуемые default constructors и aliases submit/cancel/replace.
  Системный exchange использует один apply(MatchingCommand) с прежней валидацией/outbox.
- Gateway/risk: неиспользуемые decision getter и onOrderStateChanged audit bridge.
  История knownStates, которую только этот bridge читал, удалена вместе с ним.
  Authoritative event/reconciliation paths и mismatch/fail-closed handling сохранены.
- Risk: constructor overload для initialPositions объединён с реальным flat-account
  constructor. Система начинает с нулевой позиции; далее она меняется через reports/recovery.
- ITCH: unused onMulticast/onUnicast wrappers и их отдельный byte-buffer path.
  Framing по-прежнему проверяется SessionReceiver, затем packet проходит transactional handler.
  Убраны неиспользуемый decoder field и projection wrapper; handler constructor стал private.
- Book: unused live-query helpers bestBid/bestAsk/levelQuantity/orders и их queryLevel.
  Клиент читает immutable L3/L2 snapshots; best prices/spread/counts в L2 сохранены.
  apply/find/snapshot(depth)/checksum остаются. Внутренний remove больше не возвращает
  значение, которое все callers игнорировали.
- L2: unused quantityAhead и его helper, а также поле, удерживавшее полный L3 source
  только ради этой функции. Checked aggregation и L2 snapshot не изменены.
- Strategy: unused onTimer и reconciliation overload без priced fills; реальный callback
  с execution authority сохранён. Убран лишний root=null и forwarding InventorySnapshot constructor.
- Simulation/trade: неиспользуемые getter/setter и вычисляемые buy/sell ID helpers.
  Response cache хранит одну Publication вместо всегда одноэлементного List.

FIX/OUCH contracts, request codecs, record equals/hashCode, используемые callbacks,
validation, checked arithmetic, atomic reservation, immutable snapshots и диагностический
checksum/outbox сохранены. Отсутствие прямого вызова не считалось достаточным основанием
удалять protocol capability или implicitly invoked Java methods.

## Проверка

Обычная Gradle invocation остановилась до компиляции системы: текущий
trading-labs/build.gradle.kts ссылается на отсутствующие :trading-orderbook и
:trading-market-data. Этот lab config вне scope очистки runtime и не изменялся.
[Лог общей configuration failure](default-build-blocked.log).

Система проверена отдельно, без конфигурации labs:

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\corretto-21.0.4'
.\gradlew.bat --configure-on-demand :trading-system:clean :trading-system:build :trading-system:simulationDemo --console=plain
```

Результат: BUILD SUCCESSFUL, 33 tests, failures/errors/skipped 0; verifyIsolation PASS.
Gradle configure-on-demand — incubating command option, не постоянное изменение проекта.
Полный root clean build этой задачей не подтверждён из-за указанного lab configuration error.

R1–R4 выполнены по два чистых run на config, по10000 исходных шагов. Exact replay,
independent oracle и SHA-256 PASS. Все readable states/counters и checksums дополнительно
сравнены с сохранённой версией до очистки и совпали exactly.

| Run | SHA-256 |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

SHA-256 проверены по фактическим canonical file bytes. [System build/demo log](system-build-and-demo.log),
[JUnit counts](test-counts.csv), R1–R4 state/.sha256 лежат рядом. Existing system tests не менялись.

## Контракт и ограничения

Runtime API намеренно сокращён: удалённые convenience/legacy methods больше недоступны
в system. Lab versions с их учебными API не затронуты. Прямые новые потребители прежних
system signatures должны использовать snapshots, matching apply и priced reconciliation.
Risk поддерживает фактически используемый flat initial account.

Условия мутаций и порядок событий используемого system flow сохранены; big-O операций
и single-owner/synchronized contracts не расширялись. Убрана лишняя retained history,
но allocations/latency не измерялись и performance claims не делаются.
