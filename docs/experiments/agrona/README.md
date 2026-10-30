# LLT-010.2 A — Agrona ManyToOneRingBuffer

Дата: 28 октября 2026. Реализация Codex по прямому заданию пользователя,
не самостоятельная работа учащегося. Этот отчёт относится к части A;
[часть B JCTools](../jctools/README.md) описана отдельно.

## Запуск и границы

```powershell
$env:JAVA_HOME = 'C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat :trading-orderbook:testAgrona
.\gradlew.bat :trading-orderbook:agronaAllocation
.\gradlew.bat clean build
```

Allocation task запускать отдельно после correctness, без других нагрузок.
`testAgrona` входит в check/build; allocation runner — только явный запуск.
Версия `org.agrona:agrona:2.6.1` зафиксирована в main и лабораторных source sets.
По дополнительному запросу AgronaQuoteChannel перенесён в
`src/main/java/org/hft/marketdata/agrona`; тесты и allocation runner используют
именно этот класс, альтернативной реализации канала нет.
Production SPSC/MPSC, их тесты и Disruptor pipeline не менялись.

Для Agrona JVM tasks установлены параметры из официальной документации:

```text
--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED
--add-opens=java.base/java.util.zip=ALL-UNNAMED
```

Они также заданы для всех Test tasks: существующие verification variants переиспользуют
main test classes, теперь включающие прикладные Agrona tests. Остальные JavaExec tasks
не изменены. Runner теперь находится в пакете `org.hft.marketdata.agrona` source set agronaLab.

## Прикладной пример в main

Все классы находятся в `src/main/java/org/hft/marketdata/agrona`:

- `AgronaQuoteChannel` — бинарный транспорт на ManyToOneRingBuffer.
- `AgronaQuoteService` — thread-safe публикация из нескольких adapters, один consumer
  thread, SPIN backpressure, обработка ошибок и graceful drain.
- `LatestQuoteHandler` — один владелец состояния котировки одного инструмента.
- `AgronaQuotesDemo` — runnable wiring с четырьмя синтетическими adapters.

```powershell
.\gradlew.bat :trading-orderbook:agronaQuotesDemo
```

Demo отправляет40000котировок,Consumer получает40000,rejected0.
Quote changes и последняя цена зависят от scheduling Producer,глобальное чередование
разных источников не фиксируется. Источники синтетические,сети и реальных feed нет.
Adapter после декодирования передаёт `service.publish(bid, ask)`; возврат подтверждает
публикацию в канал,а не завершение обработки Consumer.

В прикладном примере bid/ask — обычные цены в ticks со spread1..3,а не закодированные
тестовые ID/sequence. Consumer проверяет type/length и правило bid>0,ask>bid,
считает received/rejected/quoteChanges и сохраняет последнюю валидную пару.
Отбракованная котировка не меняет последнее валидное состояние.
Правило положительного spread относится к этому примеру,не ко всем feed.

Payload остаётся16bytes,поэтому source ID,feed sequence,instrument ID и timestamp
не передаются. Пример показывает один общий входной поток одного инструмента в порядке
резервирования записей; он не вычисляет best quote между venues и не выявляет feed gaps.
Чтобы поддержать несколько инструментов/venues или source freshness,потребуется
отдельно спроектировать более богатый message schema,а не прятать metadata в цене.

Consumer сохраняет только primitive values и не удерживает Agrona buffer после callback.
Пока сервис работает,его mutable состояние наружу не выдаётся; после успешного close
`summary()` возвращает immutable record. Thread.start безопасно публикует канал,
join публикует конечное состояние Consumer,summary/close синхронизированы.
Consumer — single writer,в publish только transport/lifecycle,бизнес-правила в handler.

close прекращает admission. Atomic in-flight counter не даёт принять незавершённый
offer за пустой канал. Consumer завершается,когда admission закрыт,in-flight offers0
и consumerPosition==producerPosition:одного poll0недостаточно из-за claim holes/padding.
Producer в retries замечает close,failure и interruption. Drain ограничен timeout;
аварийный abort прерывает Consumer и даёт1s cleanup grace,ошибка не возвращает successful summary.
Producer threads принадлежат вызывающему коду;demo всегда interrupt/join своих threads.
Consumer использует SPIN,поэтому idle тоже расходует CPU.
Direct buffer освобождается JVM после утраты ссылок,close не обещает немедленный native free.

Пять прикладных tests проверяют4P/1C drain,invalid-price rejection,last valid quote,
close во время активной публикации,interrupted publish и empty/idempotent shutdown.
Полный clean build после переноса в main успешен:265JUnit executions,failures0.
[JUnit XML прикладного сервиса](main-correctness.xml).
Handler O(1),память фиксирована,claim содержит CAS contention;число SPIN retries
не имеет фиксированной верхней границы. Новых performance measurements сервиса нет:
ранее сохранённые0bytes относятся к каналу с лабораторным audit,до переноса в main.

## Контракт канала

`AgronaQuoteChannel(MessageHandler)` создаёт один direct ByteBuffer, один UnsafeBuffer,
один ManyToOneRingBuffer и сохраняет заранее созданный callback.
Data region32768bytes + Agrona trailer768bytes =33536bytes в direct ByteBuffer.
Тип сообщения1, payload16bytes:bid и ask по8bytes, явно LITTLE_ENDIAN.

- `offer(bid, ask)`: tryClaim→заполнение payload→commit. При отсутствии capacity
  возвращает false без публикации сообщения. При исключении после claim выполняется abort.
- SPIN policy реализована вызывающим Producer: повторять тот же offer до успеха,
  проверяя interruption/worker failure между retries. Переходить к следующему localSequence
  разрешено только после успешного offer.
- `poll(limit)`: один Consumer вызывает ring.read с сохранённым MessageHandler.
  limit должен быть положительным. Возвращается число доставленных сообщений,
  а не число освобождённых записей: padding/abort не вызывают callback.
- `poll()==0` не доказывает пустоту: возможен незавершённый claim в начале,
  а также read только завершающего padding перед чтением следующего физического блока.
- Callback читает только переданный offset/length и не сохраняет/не мутирует buffer.
  Payload borrowed до возврата onMessage. Reentrant/concurrent poll не поддерживается.
- Исключение callback — ошибка приложения, не запрос на redelivery: read очищает
  пройденный участок в finally. Runner передаёт первую ошибку координатору и завершает run.

Package-private claim/write/commit/abort методы нужны для детерминированных сценариев
и используются самим offer. Публичный API не выдаёт ring buffer или mutable buffer наружу.
Claim принадлежит одному Producer до ровно одного commit либо abort; старый offset
нельзя использовать после завершения claim.

## Конкурентность и инварианты

Четыре platform Producer threads и один platform Consumer thread.
Producer ID0..3 и localSequence кодируются как `bid = (producerId << 32) | localSequence`,
`ask=bid+1`. Для используемых sequence кодирование однозначно; runner запрещает выход
за32-bit sequence. Consumer проверяет type/length,bid/ask и точное совпадение
localSequence с собственным next[producer]. Все audit counters single-writer,
координатор читает их только после join.
Exact per-producer order плюс exact final count выявляют duplicates/loss;
первое нарушение завершает run ошибкой, успешные отчёты печатаются только после проверки totals.

Agrona2.6.1 резервирует byte ranges через CAS tail. tryClaim отмечает record length
отрицательным; commit публикует положительную длину release write. Consumer читает
длину volatile, затем payload: это обеспечивает visibility после commit.
Consumer освобождает прочитанный участок и публикует head release; Producer читает head
volatile при проверке capacity. Abort меняет type на padding и публикует положительную
длину, позволяя Consumer пропустить запись. Место освобождается Consumer, не самим abort.
Незавершённый ранний claim блокирует чтение более поздних committed records;
гарантировать progress при остановленном owner нельзя. Автоматический unblock не используется.

Shared failure — AtomicReference, phase coordination — CountDownLatch,
worker state/results — Thread.start/join. Worker creation и все lambda/callback объекты
созданы до измеряемых loops. В циклах нет logging, boxing, новых handlers/buffers.
Все coordinator waits ограничены, при завершении/ошибке workers interrupt/join,
cleanup имеет отдельный общий5s deadline. Timeout не считается успешной обработкой.

offer содержит CAS retries; верхняя граница числа retries при contention отсутствует.
Копирование фиксированного payload O(1). poll обрабатывает до limit сообщений
и padding в текущем непрерывном участке; память канала O(data capacity + trailer),
audit O(producers), память не растёт с числом сообщений.

## A-001–A-008

| ID | Проверка |
|---|---|
| A-001 | Одно сообщение:bid/ask,type1,length16,offset,empty poll и poll limit |
| A-002/A-003 | 4P×100000=400000,exact totals,strict per-producer ordering,payload,без loss/duplicates |
| A-004 | В свежий buffer без Consumer помещается1365записей; следующий tryClaim возвращает INSUFFICIENT_CAPACITY; после drain запись снова проходит |
| A-005 | P1 claims A и ждёт latch; P2 commits B; Consumer read=0; после commit A получены A,B |
| A-006 | Та же синхронизация,но P1 aborts A; после этого получена только B |
| A-007 | 10000quotes,не менее7переходов через конец кольца,exact payload/order/totals и совпадение head/tail после drain |
| A-008 | Отдельный allocation runner:ThreadMXBean,4P/1C,после initialization и warmup |

A-002 и A-003 проверяются в одном replay; A-005/A-006 — два параметризованных сценария.
Итого6JUnit executions покрывают A-001–A-007. A-008 выполняется отдельной JVM task.
Финальный clean build успешен:260JUnit executions,failures0.
[JUnit XML новых тестов](correctness.xml).
В A-005/A-006 два Producer threads,Consumer — test coordinator; sleep не используется.
После abort A ожидается1committed message B и1явно отменённая запись A:
отмена не считается потерей. Глобальный interleaving разных Producer заранее не фиксируется.

## Почему32768/16не равно ёмкости в сообщениях

Agrona — бинарный канал с records разной длины, поэтому capacity измеряется в bytes.
У каждого record есть header8bytes:4length+4type. Начала records выровнены по8bytes.
Для нашего сообщения:

```text
record bytes = align(header8 + payload16, alignment8) = 24
floor(32768 / 24) = 1365 records, остаток 8 bytes
```

В этом конкретном случае дополнительного alignment padding внутри записи нет,
но header уже уменьшает вместимость относительно ошибочных2048сообщений.
Record не разбивается через конец кольца: оставшиеся8bytes становятся padding,
новая запись размещается в начале после проверки свободного места.
При других размерах records добавляется alignment padding; стартовые head/tail
и остаток до конца определяют возможность следующего claim.
Даже неуспешный tryClaim может добавить end padding — это не отправленное сообщение.
Trailer768bytes содержит counters/cache-line separation и находится вне32768data bytes;
передать Agrona ByteBuffer только32768bytes было бы неправильной конфигурацией.

## Локальный результат allocation run

Windows11 amd64,OpenJDK21+35-2513,default GC,без affinity; JVM args сохранены в raw.
Сначала correctness400000сообщений. Затем одна JVM,пять trials,в каждом новые channel/workers:
warmup100000сообщений на Producer (400000всего) и measured100000на Producer (400000всего).
Одинаковые threads и канал проходят обе фазы. Measurement gate открывается после
завершения всех warmup Producer и полного warmup drain Consumer.

На каждом worker ThreadMXBean снимает baseline после measurement gate,
final value — сразу после measured loop. Producer interval включает payload encoding,
offer,claim,write,commit,full retries и cancellation checks; Consumer interval включает
poll/read,callback audit и empty/padding retries. Оба helper loop paths прогреты.
Counter support/enabled и неотрицательные значения проверяются; обращения к counter прогреваются.
Initialization,thread startup,latch waits,post-validation,join,формирование отчёта и GC direct
buffer после завершения исключены. Это per-thread heap allocation deltas,не расход direct memory.

```text
Correctness:
  Published: 400000
  Consumed: 400000
  Per producer: [100000, 100000, 100000, 100000]
  Lost / duplicates / order violations / payload violations: 0 / 0 / 0 / 0

A-008 allocation bytes, each of 5 trials:
  Producer 0: 0
  Producer 1: 0
  Producer 2: 0
  Producer 3: 0
  Consumer:   0
```

[Raw output](allocation-run.txt). Наблюдение относится только к указанным warmed intervals
на этой JVM,а не к allocations всей JVM или любых workloads. Throughput/latency и сравнения
с MPSC/Disruptor не проводились.

## Первоисточники

- [Agrona Direct Buffer: JVM opens,alignment,byte order](https://aeron.io/docs/agrona/direct-buffer/).
- [Официальные sources Agrona2.6.1 в Maven Central](https://repo.maven.apache.org/maven2/org/agrona/agrona/2.6.1/agrona-2.6.1-sources.jar):
  ManyToOneRingBuffer,RecordDescriptor,RingBufferDescriptor. Эти sources прочитаны при реализации.
- [Java21 ThreadMXBean](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
