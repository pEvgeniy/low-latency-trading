# Bounded MPSC Ring Buffer

Реализовано Codex по прямому запросу пользователя 24 октября 2026 года.
Отдельное concurrency-упражнение; domain OrderBook и roadmap exit criteria не меняются.

Исходник: `trading-market-data/src/main/java/org/hft/concurrent/MpscRingBuffer.java`.
Java 21, default capacity 1024, четыре producers в нагрузочном тесте, один consumer.
Новых dependencies и JVM flags нет.

## API и инварианты

- `offer(long bid, long ask)` возвращает true только после публикации своего payload.
  False означает наблюдавшееся заполнение; caller самостоятельно выбирает retry/backpressure.
  Занятыми считаются и опубликованные сообщения, и незавершённые reservations.
- `poll(Message target)` возвращает `SUCCESS`, `EMPTY` или `PENDING`.
  `EMPTY`: следующий ticket не опубликован и reservation cursor равен consumer cursor.
  `PENDING`: следующий ticket зарезервирован, но его публикация ещё не наблюдалась.
  При concurrent publication статус может сразу устареть; caller повторяет poll.
  Consumer никогда не обходит publication hole ради следующего готового сообщения.
- `EMPTY`/`PENDING` не меняют target; null всегда вызывает NPE до изменения состояния.
  `Message` — вложенный reusable holder с `bid()`/`ask()`, по образцу SPSC Message.
  Все long payloads допустимы, рыночной валидации транспорт не выполняет.
- FIFO задаётся последовательностью успешных CAS tickets, а не временем возврата offer.
  Последовательные offer одного producer сохраняют его порядок.
- Capacity — положительная степень двойки до 2^29 включительно (payload array capacity*2).
  Слот `(int) ticket & mask` содержит ровно одну пару bid/ask.
  Число outstanding reservations не превосходит capacity.

Буфер должен быть safely published перед запуском workers. Только один поток вызывает poll;
target принадлежит consumer и переиспользуется после копирования. Producers не получают
доступ к слотам. Смена consumer требует внешнего happens-before и отсутствия перекрытия.

## Claim, publication и happens-before

1. Producer читает reservation cursor через getVolatile и consumed boundary через getAcquire.
   Если наблюдаемый modular distance меньше capacity, CAS резервирует ticket.
   Проигравший CAS перечитывает оба cursor: устаревший snapshot не даёт claim чужого места.
2. Владелец ticket записывает обычные long bid/ask в заранее созданный массив.
   Затем `published[slot] = ticket` через setRelease.
3. Consumer проверяет только свой следующий ticket через getAcquire на published[].
   Matching release/acquire упорядочивает payload writes перед payload reads.
   Успешный CAS другого producer не публикует ещё не записанный payload предшественника.
4. Consumer копирует оба поля в target и освобождает слот setRelease consumed cursor.
   Producer должен прочитать этот boundary через getAcquire перед повторной записью:
   чтение предыдущего payload завершается до перезаписи слота.

Published хранит **ticket поколения**, а не boolean. Старый ticket после оборота кольца
не совпадает с ожидаемым новым; очистка published не требуется. Счётчики используют
modular long arithmetic; тесты проходят signed overflow и переход -1→0.

`poll` имеет O(1) время. `offer` — O(1) работы на CAS attempt, но число retries не ограничено:
отдельный producer может голодать. Память O(capacity), выделяется при конструировании.
В валидных production offer/poll нет new, boxing, per-message callbacks, synchronized или Lock.
Enum statuses создаются при инициализации; target создаётся один раз до рабочего цикла.

**Progress:** producer, остановленный после claim, удерживает FIFO и постепенно заполняет
буфер, даже если другие producers уже опубликовались. Алгоритм не заявляется lock-free или
wait-free. Безопасного reclaim/cancel зависшего ticket здесь нет.
Package-private constructor принимает тестовый LongConsumer hook сразу после claim;
обычные constructors устанавливают null. Hook используется только deterministic test,
может блокировать и не входит в production allocation contract. Исключение hook оставит hole.

## Проверки и воспроизведение

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:test --tests 'org.hft.concurrent.MpscRingBuffer*' --console=plain
.\gradlew.bat clean build --console=plain
```

Тесты входят в обычный test/build. Targeted run включает 19 JUnit executions:
capacity validation, full/empty, неизменность target при неуспехе, null, крайние payloads,
independent FIFO model, slot reuse, overflow, delayed publication и три stress configurations.

Deterministic scenario использует CountDownLatch, без sleep: producer 1 получает ticket 0
и ждёт перед payload; producer 2 публикует ticket 1 и завершается; consumer получает PENDING,
а offer при capacity 2 отклоняется. После resume читаются payload 0, затем payload 1.
Дополнительно проверяются reuse slot 0 до чтения slot 1 и тот же сценарий на границах long.
Latch задаёт тестовый interleaving; concurrent stress отдельно проверяет обычный production path.

Stress: 4 producers + 1 consumer, capacity 1/2/1024. Перед измерением allocations отдельное
кольцо передаёт 800 000 warmup messages. Measured region передаёт 100 000 / 100 000 /
10 000 000 messages соответственно (в последнем случае 2 500 000 на producer).
Уникальный bid кодирует producer и его sequence; ask = bid + 1. Consumer проверяет
диапазон, payload invariant, bitmap отсутствия duplicates, ожидаемый sequence каждого
producer, затем полноту bitmap и final EMPTY. Есть общий start gate, ограниченные ожидания,
распространение worker failures и interrupt cleanup. Периодические spins создают skew.

Локальный targeted run и полный `clean build` 24 октября 2026: OpenJDK 21+35,
Windows amd64, все проверки прошли. Полная сборка выполнила 184 JUnit executions,
включая 19 MPSC. ThreadMXBean delta `[P0,P1,P2,P3,C]` в обоих запусках:

| Capacity | Messages после warmup | Allocated bytes пяти workers |
|---|---:|---|
| 1 | 100 000 | [0, 0, 0, 0, 0] |
| 2 | 100 000 | [0, 0, 0, 0, 0] |
| 1024 | 10 000 000 | [0, 0, 0, 0, 0] |

Измеряются heap allocations текущего platform thread через ThreadMXBean до/после его
transfer loop, включая проверки consumer, но без setup, latch barrier, logging и assertion
framework. Счётчики приблизительные по контракту JDK; при отсутствии extension тесты
проверяют correctness и явно сообщают, что allocations не измерены. Это локальное
свидетельство после warmup, а не утверждение zero-GC для всей JVM. XML с counters:
`trading-market-data/build/test-results/test/TEST-org.hft.concurrent.MpscRingBufferStressTest.xml`.
Обычный Gradle clean удаляет этот генерируемый файл; таблица сохраняет полученное наблюдение.

Throughput/latency и GC всей JVM не измерялись. Stress и deterministic interleaving
дополняют рассуждение по JMM, но не доказывают все возможные исполнения; JCStress не добавлялся.

## Первоисточники

- [Java 21 VarHandle: CAS и release/acquire](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [JLS 17.4.5: happens-before](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
- [Java 21 ThreadMXBean: allocation counters](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
