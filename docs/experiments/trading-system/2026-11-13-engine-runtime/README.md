# LLT-025.1 — Trading Engine Runtime & State Ownership

По прямому запросу пользователя Codex добавил работающее Java21 application в
`trading-system`. Это реализация Codex, не самостоятельная работа учащегося.
Бизнес-компоненты сохранены; JMH и performance experiments в этой задаче не запускались.

## Inspection и dependencies

- LLT-024.1 уже разделяет `SimulatedTradingClient` (ITCH reconstruction, quote management,
  lifecycle, risk, accounting) и `SimulatedExchange` (authoritative MatchingEngine,
  нормализованные reports, архив authority). Их используем как есть, через adapter.
- `TradingSimulation` и scheduler остаются прежней deterministic simulation; её event loop
  не пригоден в качестве асинхронного runtime: один caller владеет и клиентом, и биржей.
- LLT-024.2 `PerformanceRing`/`SpscMode` подтверждают нужные границы, но остаются measurement
  tooling. Runtime не зависит от performance source set и не использует benchmark loops.
- `RuntimeSpsc` — независимый object-payload port release/acquire протокола LLT-005;
  `RuntimeMpsc` — object-payload port ticket/publication протокола LLT-007. Исходники labs
  не подключены и не менялись. MPSC producer, остановленный после claim, задерживает FIFO;
  очередь не объявляется lock-free. Стресс-тесты проверяют publication/reuse и wraparound.
- Единственное изменение существующего клиента: `pauseOwnReports()` сохраняет reports
  до reconciliation при disconnect/UNKNOWN. Нельзя пытаться применять обычные reports
  к halted lifecycle. Существующие monitors, checks, FIX/OUCH и Cancel→Ack→New сохранены.
- Gradle: прежние три проекта; system теперь использует стандартный `application` plugin.
  Main class — `org.hft.simulation.TradingEngineMain`. Main/runtime — только JDK;
  tests — JUnit6. Нет project dependencies, новых библиотек или source roots.
  `verifyIsolation` остаётся в check; performance tooling и его dependencies не входят
  в application distribution/runtimeClasspath.

## Архитектура и ownership

```mermaid
flowchart LR
  C[CLI / embedded control callers] -->|bounded MPSC controls| T[Trading Engine owner]
  T --> B[Client L3 + Strategy + Quotes + Risk + Own orders]
  T -->|bounded SPSC outbound| E[Exchange / I/O worker]
  E --> M[Existing SimulatedExchange + MatchingEngine]
  E -->|bounded SPSC feed| T
  E -->|bounded SPSC executions and authority| T
  T -->|bounded SPSC ordered journal| J[Journal writer]
  J --> F[CRC framed journal file]
  F --> R[Offline replay / simulator restart]
```

| State | Единственный writer | Доступ других потоков |
|---|---|---|
| Client L3, ITCH sequencing/recovery | trading-engine-owner | только immutable input messages |
| Strategy, QuoteManager, accounting | trading-engine-owner | terminal detached result |
| RiskManager, lifecycle tracker, reservations | trading-engine-owner | terminal detached result |
| Engine lifecycle, sequence, logical clock | trading-engine-owner | volatile immutable View |
| MatchingEngine, exchange archives, request dedup | exchange-io | detached deliveries/authority |
| Journal file/codec/checksum serialization | trading-journal | bounded queue immutable entries |
| Stop/kill/loss transport signals | atomic latches | owner превращает сигнал в sequenced event |

`EngineState` держит client private, проверяет Thread identity перед каждой операцией,
включая queries. Runtime не выдаёт наружу domain references, reservations, buffers или
mutable nodes. Объекты state создаются и replay выполняется на owner thread. Existing
внутренние synchronized guards сохранены. `View` не даёт разрешения на dispatch.
Отдельные feed и execution SPSC имеют одного producer — exchange worker; consumer — owner.
Outbound — owner→exchange. Все остальные источники используют MPSC.

Release→acquire публикация cursor/slot делает immutable payload видимым consumer;
release→acquire consumer cursor разрешает повторное использование slot. Thread.start,
volatile status и завершение futures публикуют startup/result boundaries. Queue tests —
свидетельство реализации этих contracts, не формальное доказательство JMM.

## Lifecycle

```mermaid
stateDiagram-v2
  [*] --> STARTING
  STARTING --> RECOVERING: initialized with risk gate closed
  RECOVERING --> ACTIVE: market ready + own reconciliation + authorized reset
  ACTIVE --> DEGRADED: gap / loss / disconnect / UNKNOWN / kill
  RECOVERING --> DEGRADED: recovery failed or new incident
  DEGRADED --> RECOVERING: explicit recover
  ACTIVE --> STOPPING: stop
  DEGRADED --> STOPPING: stop
  RECOVERING --> STOPPING: stop
  STOPPING --> STOPPED: settled boundary or deadline, obligations reported
  STARTING --> FAILED: startup failure
  ACTIVE --> FAILED: runtime / journal failure
  RECOVERING --> FAILED: runtime / journal failure
  DEGRADED --> FAILED: runtime / journal failure
  STOPPING --> FAILED: runtime / journal failure
```

Fresh startup отключает risk и gateway ещё до начала loop. Пустой bootstrap сам по себе
не разрешает торговлю. Recovery получает от exchange detached market history и own authority
на FIFO boundary outbound, применяет недостающий feed и priced executions, выполняет
reconciliation. Успех оставляет RECOVERING; `authorize(operator,true)` — отдельный input.
Late recovery не отменяет kill/stop. Restart всегда снова входит в RECOVERING.

Kill/stop latches не требуют свободного control slot. Их linearization point — применение
owner-ом записанного control event: они не прерывают уже выполняющийся event задним числом.
Kill блокирует последующий risk-increasing dispatch и использует прежние emergency cancels.
STOPPING продолжает принимать executions/feed, pump-ит cancellation, запрещает новые controls.
По `shutdown-ms` ожидание obligations прекращается; STOPPED не означает, что orders погашены.
`Report.unresolved`, outstandingNotional и journal показывают pending/unknown/live orders.
`close()` бросает exception при FAILED или unresolved, поэтому AutoCloseable caller не
получает молчаливое успешное завершение с непогашенными obligations.
Worker joins ограничены 1s exchange + 2s journal; workers daemon. При join/I/O failure report
сообщает FAILED. Это bounded waiting policy, не hard real-time гарантия JVM/GC или filesystem.

## Очереди и overload

| Queue | Bound по умолчанию | Full policy |
|---|---:|---|
| Feed SPSC | 1024 | не перезаписывать; count + atomic loss latch; owner DEGRADED/desynchronized; explicit archive recovery |
| Executions/authority SPSC | 1024 | удержать delivery у I/O producer, loss latch немедленно; bounded retry; при deadline FAILED; authority сохраняется на exchange |
| Outbound SPSC | 1024 | admission false = DEFINITELY_NOT_SENT; existing risk code освобождает только эту unsent reservation |
| Control MPSC | 1024 | exceptional future RejectedExecutionException; caller явно retry; stop/kill идут отдельными latches |
| Journal SPSC | 4096 | admission проверяется ДО mutation; при full FAILED и закрытый gate; незаписанная обработка не продолжается |

SENT здесь означает только принятие локальным transport, не ACK. После передачи в outbound
pending exposure сохраняется; ошибка worker не освобождает его. Reducer отдельно проверен
для UNKNOWN: disconnect + retained reservation до authoritative reconciliation. Simulator
adapter штатно возвращает SENT/DEFINITELY_NOT_SENT; UNKNOWN fault покрыт scripted handoff test.
Повторное событие fill не меняет position/cash/risk второй раз. Loss execution не оставляет ACTIVE.

## Event order и replay

Loop каждый round проверяет emergency signals, drain-ит до batch executions, затем до batch
feed, затем до batch controls. Batch default32, idle — `parkNanos(50000)`. STOPPING tick не чаще
1ms обслуживает existing gateway deadlines/tokens. Очереди сохраняют FIFO каждого канала;
между каналами live order зависит от scheduling и фиксируется монотонным engineSequence.
Logical nanos — elapsed monotonic time, также записывается, а при replay берётся из journal.

Journal entry: sequence, logical time, immutable input, ordered outbound commands/outcomes,
failed-application marker. Writer thread кодирует version1 allowlisted records в CRC32 frames;
footer содержит count и canonical SHA-256 terminal state. Reflection/encoding/checksum и диск
не исполняются в ACTIVE owner loop. `EngineJournal.replay` запускает тот же reducer, сравнивает
каждый outbound command и воспроизводит outcome; полный state/checksum должны совпасть.
Terminal result содержит L3/FIFO, orders, execution journal, accounting, risk, gateway и unresolved.
Shutdown audit независимо сравнивает client book и BigInteger accounting fold с exchange authority,
включая position/cash/fills/MTM, risk position и отсутствие оставшихся commitments.

Файл создаётся CREATE_NEW: существующий journal не перезаписывается. Clean simulator restart
`--resume` проверяет историю, восстанавливает client на owner и existing MatchingEngine на exchange
worker, снова закрывает gate. Новый journal содержит полный прежний prefix. Pending/unknown
obligations сохраняются до recovery; recorded accepted commands восстанавливают simulated exchange
с прежними request IDs и его dedup. Это simulator-only restore, не алгоритм reconnect реальной биржи.

In-flight reports и feed gaps перед authority boundary не отменяют уже выполняющийся recovery:
reports остаются buffered, а history authority закрывает gap. Responses сопоставляются по recovery
request ID. Queue-loss incidents, kill и stop по-прежнему закрывают gate и делают прежний response
недействительным. Внешний simulator input не может использовать own participant MM в обход risk.

Torn tail даёт readable prefix с clean=false; CRC corruption отклоняется. Unclean history можно
инспектировать `--replay`, но live resume отклоняется: async journal не доказывает, какие последние
commands достигли exchange. Требуется external authority. Replay не имеет права dispatch.

## CLI и distribution

Из корня workspace (JDK21):

```powershell
.\gradlew.bat :trading-system:run --args="--journal=build/reports/engine/demo.llt --queue-capacity=1024 --journal-capacity=4096 --batch=32 --idle-nanos=50000 --shutdown-ms=3000 --operator=demo-operator"
.\gradlew.bat :trading-system:run --args="--replay=build/reports/engine/demo.llt"
.\gradlew.bat :trading-system:run --args="--resume=build/reports/engine/demo.llt --journal=build/reports/engine/restarted.llt"
.\gradlew.bat :trading-system:installDist
.\trading-system\build\install\trading-system\bin\trading-system.bat --journal=standalone.llt
```

JavaExec working directory — `trading-system`, поэтому `build/reports/engine` в run args
относится к этому модулю. Можно передать absolute paths. При повторе выбирайте новый filename.
Без args создаётся уникальный journal. CLI запускает конечный demo, а не benchmark; embedded API
`new TradingEngine(config)` живёт до `requestStop/close`, принимает control futures/external commands.
Shutdown hook ждёт bounded completion и печатает unresolved. CLI operator — демонстрационная
authorization, не аутентификация пользователя. Нет сетевого control endpoint.

## Verification и ограничения

Результаты demo/build и test counts приведены в [verification](verification.md).
Специализированные tests покрывают ownership, startup authorization, реальные matching fills,
dedup, gap/recovery, pending/UNKNOWN, kill, critical overflow gates, outbound not-sent,
shutdown/restart, journal roundtrip/CRC/torn tail и queue ordering при wraparound.
Прежние simulation R1–R4, FIX/OUCH/risk/replay и performance correctness suites не отключены.

Оставшиеся ограничения:

- Только один TEST instrument/account и synthetic in-process exchange; real network adapters не добавлены.
- Journal асинхронный, без fsync-before-send и без durable outbox. Clean footer означает drain/close,
  а не power-loss durability. Нельзя утверждать crash-safe exactly-once execution.
- Все queues bounded по числу messages; размер recovery payload и existing histories не bounded
  общим memory budget. Full authority/history обрабатывается только в suspended RECOVERING;
  terminal snapshots/audits — после остановки ACTIVE. Recovery пока может быть дорогим.
- Существующий strategy path материализует live book и existing domain-код использует allocations,
  monitors и некоторые history scans. В этой задаче они не оптимизировались.
- Timer polling, park и daemon termination — baseline lifecycle policy; affinity, realtime scheduling,
  multi-instrument sharding, GC tuning, latency targets и benchmarks здесь не исследовались.
- MPSC stalled producer может задержать normal controls. Emergency stop/kill и shutdown deadline
  обходят эту очередь; это не доказывает lock-free progress всех producers.
- Canonical state использует существующий serializer v1; journal whitelist v1 зависит от schemas
  records. Для schema evolution понадобится явная миграция, сейчас несовместимый input отклоняется.

Следующий этап не начинался.
