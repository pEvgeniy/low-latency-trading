# LLT-018.1 — SBE → L3 Order Book

Реализована часть A (correctness) по прямому запросу пользователя. Метрики,
timestamp fields, histograms, performance runners и profiling в этот source set не добавлены.
`nanoTime` используется только для bounded lifecycle, а не измерения операций.

```text
DeterministicFeed → SBE encoder → Aeron IPC / UDP loopback
  A: receiver → L3Codec → BookReconstructor → OrderBook.apply
  B: receiver → L3Codec → EventHandoff → book thread → BookReconstructor → OrderBook.apply
```

В обоих случаях receiver — отдельный поток относительно synthetic sender.
В A приём, decode, sequence validation и книга работают в одном receiver thread.
В B validation и книга принадлежат отдельному book thread. Сеть и sender остаются
в одной JVM; UDP использует динамический loopback port. Это конечный correctness
replay, а не сервис подключения к реальной бирже.

## Как читать код

1. [BookPipelineDemo](src/main/java/org/hft/experiments/pipeline/BookPipelineDemo.java) —
   четыре конфигурации, сравнение с прямым replay той же последовательности в книге.
2. [DeterministicFeed](src/main/java/org/hft/experiments/pipeline/DeterministicFeed.java) —
   все пять событий, обе стороны, ID reuse, same-price REPLACE, полное исполнение;
   итоговая книга непустая, поэтому потерянный хвост не маскируется пустым состоянием.
3. [L3Codec](src/main/java/org/hft/experiments/pipeline/L3Codec.java) —
   SBE boundary и adapter в существующий `BookEvent`.
4. [BookReconstructor](src/main/java/org/hft/experiments/pipeline/BookReconstructor.java) —
   sequence state machine и единственное место вызова `OrderBook.apply`.
5. [EventHandoff](src/main/java/org/hft/experiments/pipeline/EventHandoff.java) —
   ownership payload slots поверх существующей SPSC очереди.
6. [AeronBookPipeline](src/main/java/org/hft/experiments/pipeline/AeronBookPipeline.java) —
   transport, workers, retry/backpressure, completion и bounded cleanup.

## Wire contract

Отдельный [L3 schema](schema/l3-event.xml): schema ID 18, template 1, version 0,
BIG_ENDIAN, header 8 + body 42 = **50 bytes**. Прежний schema 17 (LLT-017.1)
и его v0/v1 codecs не изменены: там нет нового ID и предусмотрен только ADD.
Используется существующий SBE generator/runtime; generated Java остаётся в build.

Body: sequence, orderId, newOrderId, priceTicks, quantity — пять `int64`,
eventType и side — два `int8`. Quantity — `long`, как в книге.
Sequence и orderId положительны. Первое ожидаемое sequence в runner — 1,
у standalone реконструктора задаётся явно. Неиспользуемые поля строго равны нулю.

| Type | Поля и проверки |
|---|---|
| 1 ADD | side=1 BUY / 2 SELL, priceTicks>0, quantity>0, newOrderId=0 |
| 2 EXECUTE | quantity>0; priceTicks/newOrderId/side=0 |
| 3 CANCEL_PARTIAL | quantity>0; priceTicks/newOrderId/side=0 |
| 4 DELETE | quantity/priceTicks/newOrderId/side=0 |
| 5 REPLACE | новый положительный ID отличается от старого, priceTicks>0, quantity>0, side=0 |

Header, exact frame length, bounds и все локальные поля проверяются до выдачи
immutable события. Flyweight и borrowed Aeron buffer не покидают receiver.
Encode проверяет поля до записи bytes. Contextual validation остаётся в текущем
`OrderBook`: active IDs, остаток, overflow, atomic REPLACE, сохранение стороны и
новый FIFO priority даже при той же цене. Matching не добавлен.

## Ошибки и последовательность

`SYNCED → DESYNCED` при gap, duplicate, out-of-order, malformed wire frame или
ошибке domain validation. Неверное событие не меняет книгу и expectedSequence;
все следующие события игнорируются. Ошибка запоминается в immutable Result.
Runner дочитывает конечный вход и дренирует handoff, не применяя события после отказа.
SPSC передаёт malformed-frame rejection в FIFO вместе с событиями, чтобы остановка
пришлась на тот же корректный префикс, что у single-thread варианта.
Sequence=Long.MAX_VALUE отклоняется до apply: wrap-around не допускается.
Reset/resync отсутствуют: продолжение требует нового согласованного snapshot/replay.
VM/resource failures не имеют transactional guarantee; worker failure прерывает run.

## Ownership и сложность

Книга не thread-safe; все её обращения принадлежат одному worker, а Result создаётся
после `join`. Он содержит только detached immutable snapshot и checksum.
Receiver и book worker имеют свои mutable codec/queue targets.

Исходная SPSC передаёт два `long`, поэтому `ready` передаёт индекс payload slot,
а `free` возвращает слот receiver только **после** обработки. Одного `ready` cursor
недостаточно: исходный `poll` освобождает queue cell раньше применения события.
`ready` release/acquire публикует payload; `free` release/acquire упорядочивает
очистку и повторную запись slot. Начальный free pool опубликован через Thread.start.
Нормальное завершение receiver публикуется через AtomicBoolean; consumer после
наблюдения completion повторно проверяет очередь перед выходом. Worker errors —
AtomicReference; `join` публикует итоговую книгу вызывающему потоку.

Decode, sequence validation и один offer/poll — O(1); мутация книги — O(log P),
где P — число уровней. Handoff — O(capacity) памяти, без копирования flyweight.
Immutable Event/BookEvent/Delivery и объекты baseline книги могут аллоцироваться.
Prepared synthetic replay требует O(events) памяти. Snapshot/checksum создаются
однократно после завершения. Утверждений о zero allocation или latency пока нет.

Один общий deadline ограничивает startup/connect, send retries, receive и drain.
Worker failure и interrupt проверяются в ожиданиях; cleanup прерывает оба worker
и ждёт их в пределах дополнительных двух секунд, сохраняя interrupt caller.
Aeron driver/client/publication/subscription закрываются через try-with-resources.

## Проверка и запуск

JDK 21, из корня репозитория:

```powershell
.\gradlew.bat :trading-labs:testBookPipeline :trading-labs:verifySbeDependencies
.\gradlew.bat :trading-labs:bookPipelineDemo
.\gradlew.bat clean build
```

`testBookPipeline` входит в check/build. Тесты проверяют wire/bounds/headers,
round-trip и buffer lifetime, все L3 операции/FIFO, gaps/duplicates, invalid domain
events и overflow без мутации, capacity=1/backpressure, четыре transport/thread
варианта с exact snapshot и checksum, drain после ошибок, deadline и interrupt cleanup.
Прямой replay служит reference для интеграции; независимая модель самой книги
остаётся в существующем `OrderBookModelTest`.

Pipeline source sets изолированы от labs/main: Agrona 2.4.0 / Aeron 1.50.4,
SBE tool отсутствует в runtime. Из market-data подключается существующий jar без
transitive зависимостей; здесь используется только его JDK-only SpscRingBuffer.
`verifySbeDependencies` проверяет также effective pipeline classpaths.

После отдельного запроса продолжить добавлен самостоятельный `bookPipelineMetrics`
source set. Читаемый код выше сохранён без instrumentation.
[Части B/C: методика, runner и анализ](../../../docs/experiments/book-pipeline/README.md).

LLT-018.2: [multicast smoke и deterministic application recovery](../../../docs/experiments/multicast-recovery/README.md).
Новые correctness-классы RecoveringBook/RecoverySmoke/MulticastSmoke используют
тот же source set; предыдущие pipelines и measurement harness не менялись.
