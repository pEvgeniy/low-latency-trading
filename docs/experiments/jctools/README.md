# LLT-010.2 B — JCTools MpscArrayQueue

Дата: 28 октября 2026. Реализация Codex по прямому заданию пользователя,
не самостоятельная работа учащегося. Только передача ссылок; pooling не реализован.

## Запуск и состав

```powershell
$env:JAVA_HOME = 'C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat :trading-orderbook:testJctools
.\gradlew.bat :trading-orderbook:jctoolsAllocation
.\gradlew.bat clean build
```

Allocation task запускать отдельно после correctness,без других нагрузок.
`testJctools` входит в check/build;allocation runner запускается только явно.
Зафиксирован `org.jctools:jctools-core:4.0.7` в source sets jctoolsLab/jctoolsTest.
Новых модулей/production dependencies нет;SPSC/MPSC,Agrona и Disruptor не менялись.
На Java21 worker JVM JCTools запускается без дополнительных JVM args.

`Quote` — immutable record из двух long,bid/ask. `JctoolsQuoteChannel` содержит одну
MpscArrayQueue capacity1024 и методы offer/poll/relaxedPoll. Ring buffer содержит
ссылки,а не сериализованные payload bytes. Очередь заранее создаёт свой reference array,
но каждый новый Quote в этом варианте создаёт Producer.

Четыре platform Producer threads,один platform Consumer,по100000сообщений на Producer.
ID и localSequence закодированы как `bid=(producerId<<32)|localSequence`,ask=bid+1.
Consumer проверяет точный next[producer],payload и конечные totals. Такой audit
выявляет loss/duplicate/order violations без event-sized seen set.
Глобальное чередование Producer заранее не фиксируется.

## Ownership текущей версии

До успешного offer ссылка принадлежит Producer. При FULL false не передаёт владение:
повторяется offer того же Quote. New Quote находится перед retry loop,а не внутри него.
После успешного offer Producer больше не изменяет событие;immutable record обеспечивает
это на уровне обычного Java API. Сохранённый alias Producer безопасен для чтения.
После poll Consumer получает исходный объект;копия Quote не создаётся.
После обработки объект может быть собран GC,если больше не осталось ссылок.
Очистка physical queue slot не меняет ранее доставленный Quote.

Безопасная публикация канала выполняется через Thread.start. В библиотеке offer
публикует ссылку ordered store,Consumer читает её volatile;это передаёт visibility
записанных до публикации полей. Consumer освобождает slot и публикует consumer index.
Audit/result arrays single-writer,координатор читает их после join.
Callback,новые lambda,boxing и logging в hot loops отсутствуют.

## J-001–J-008

| ID | Проверка |
|---|---|
| J-001 | Empty→offer→poll,assertSame исходной ссылки,bid/ask,null offer запрещён |
| J-002/J-003/J-004 | 4P×100000,все400000доставлены,exact totals,без duplicates/loss,strict producer order;отдельно для poll и relaxedPoll |
| J-005 | 1024успешных offer,следующий false;после одного poll retry той же ссылки успешен,все ссылки доставлены ровно по разу |
| J-006 | 10000передач с wrap-around,assertSame на каждом сообщении;первая удержанная ссылка не меняется;оба poll варианта |
| J-007 | Отдельная JVM task,ThreadMXBean каждого worker,с новым Quote на сообщение |
| J-008 | Оба метода возвращают null в quiescent empty;после завершения Producer возвращают все опубликованные ссылки в FIFO,затем null;дополнительно разобраны исходники |

Всего7JUnit executions покрывают J-001–J-006 и J-008. J-007 — отдельное измерение.
Полный clean build успешен:272JUnit executions,failures0.
[JUnit XML новых тестов](correctness.xml).
При проверке сборки отдельно согласован пакет существующего Disruptor-теста с уже
перенесёнными классами org.hft.marketdata.disruptor;production реализация не менялась.
Основной4P replay объединяет J-002/J-003/J-004,параметризованы J-006/J-008.
Ошибка Consumer/Producer передаётся через AtomicReference,run не выдаёт успешный
отчёт при ошибке или incomplete totals. После нормального drain workers join.

## J-008: poll и relaxedPoll

В исходниках4.0.7 offer сначала CAS-резервирует producer index,затем публикует ссылку.
Если head slot пока null,`poll()` сверяет producer index:при reservation он ждёт
публикации в цикле внутри метода. `relaxedPoll()` сразу возвращает null.
Оба сохраняют FIFO и не обходят незаполненный head. Null от relaxedPoll не доказывает
empty;нельзя по нему завершать Consumer до обработки ожидаемых сообщений.
Relaxed не означает небезопасное чтение payload или переупорядочение элементов.
После completed offers без конкурентных producers оба метода доставляют один FIFO.

Тесты проверяют эту общую часть контрактов и concurrent delivery обоих вариантов.
Различие на publication hole установлено из исходников;мы не останавливаем поток
между CAS и публикацией,не меняем библиотеку и не создаём synthetic hole через reflection.
Поэтому тесты не заявляют детерминированное наблюдение этой внутренней паузы.

Внутренний цикл строгого poll не проверяет interruption. Coordinator timeout не может
прервать такой вызов,если owner reservation перестал выполняться. Поэтому concurrent
replay и allocation run выполняются в дочерней JVM с внешним60s watchdog:при зависании
процесс принудительно завершается,cleanup ограничен5s,тест считается failed.
Внутри JVM phase/join timeout15s,worker cleanup2s. Нормальное завершение — join всех
workers;kill используется только как крайняя граница при неуспешном завершении.

offer содержит CAS retries;число retries при contention не ограничено константой.
poll может ждать producer publication. RelaxedPoll делает одну проверку head slot
без этого ожидания;это не гарантия немедленной доставки при pending reservation.
Канал хранит O(capacity) ссылок,audit — O(producers);суммарные allocations растут
с числом созданных Quote,даже когда размер самой очереди ограничен.

## J-007: allocation result

Windows11 amd64,OpenJDK21+35-2513,worker JVM args[],default GC,без affinity.
Сначала два correctness replay по400000сообщений:poll и relaxedPoll.
Затем5sequential trials в одной worker JVM,каждый с новыми channel/workers.
На Producer100000warmup+100000measured,всего400000warmup+400000measured/trial.
Warmup полностью drained до открытия measurement gate,workers те же в обеих фазах.

ThreadMXBean support/enabled/неотрицательные counters проверяются;counter calls прогреты.
Producer interval включает создание Quote,offer и retries,cancellation checks.
Consumer interval включает poll,null retries и audit. Initialization,запуск потоков,
latch waits,join,post-validation,форматирование отчёта вне измерения.
Созданные Quote уходят через очередь другому потоку;hot loop не заменён precomputed data.

Каждый из5trials:

| Worker | Allocated bytes | B/измеряемое сообщение этого worker |
|---|---:|---:|
| Producer0 | 3200000 | 32 |
| Producer1 | 3200000 | 32 |
| Producer2 | 3200000 | 32 |
| Producer3 | 3200000 | 32 |
| Consumer | 0 | 0 |

Каждый trial доставил800000сообщений с warmup;измеряемый интервал —400000.
На весь measured stream Producer выделили12800000bytes,32B на созданный Quote
в этом окружении. Источник — намеренный new Quote один раз на сообщение.
Это наблюдаемый worker allocation delta,не универсальный object size для любого JVM layout.
Без отдельного preallocated control мы не выдаём его за изолированное измерение
внутренних allocations JCTools. Нулевые consumer allocations относятся к данному audit.
Throughput/latency и performance-сравнение с Agrona/MPSC/Disruptor не выполнялись.

[Raw output](allocation-run.txt).

## Предложение: переиспользование объектов без allocations на сообщение

Это только архитектура будущего варианта,без кода pooling. Текущий immutable Quote
не превращаем в mutable:для меняющегося payload понадобится отдельный pooled type,
например с final ownerId и mutable bid/ask. Бизнес-семантика передачи котировки сохраняется.

Для каждого Producer заранее создать собственный наборNобъектов и локальный free list.
Общий forward channel — MpscArrayQueue. От Consumer к каждому Producer — отдельная
SPSC return queue,предварительно выделенная и способная вместить весь пул этого Producer.

```text
Producer free list
      | take:Producer получает исключительное владение
      v
Producer заполняет объект,при FULL повторяет offer того же объекта
      | successful offer:владение передано
      v
Forward MPSC queue -> Consumer читает/обрабатывает
      | обработка полностью завершена,ссылок больше не удерживает
      v
Return SPSC queue владельца -> Producer free list
```

Наличие свободного forward slot не разрешает изменять объект:Consumer мог уже poll
и освободить slot,но всё ещё читать payload. Разрешение на reuse даёт только возврат
конкретного объекта после завершения обработки. Публикация return reference release
и чтение Producer acquire передают владение обратно;новую запись полей выполняет
только получивший объект Producer. Объект находится ровно в одном состоянии/месте,
двойной offer и двойной return запрещены.

При false offer объект остаётся у Producer;при отмене до успешной публикации его
можно вернуть в свой free list. После успешного offer отмена Producer не даёт права
вернуть объект себе. Если Consumer передаёт ссылку в asynchronous processing,
return откладывается до завершения последнего пользователя:нужен отдельный lease/
acknowledgement protocol. Нельзя сохранять alias и читать его после return.

Если free list пуст,Producer обслуживает return queue и ждёт:это backpressure пула.
Возвраты нельзя терять или молча сбрасывать. Capacity return queue не меньше размера
соответствующего пула:при single return на объект всеNвозвратов помещаются даже без
прогресса Producer. Ошибка этого инварианта — ошибка ownership protocol.
Memory bounded размером заранее созданных пулов;GC сам по себе владение не обеспечивает.

## Первоисточники

- [JCTools4.0.7 MpscArrayQueue:offer,poll,relaxedPoll](https://github.com/JCTools/JCTools/blob/v4.0.7/jctools-core/src/main/java/org/jctools/queues/MpscArrayQueue.java).
- [JCTools4.0.7 UnsafeRefArrayAccess:ordered publication и volatile reads](https://github.com/JCTools/JCTools/blob/v4.0.7/jctools-core/src/main/java/org/jctools/util/UnsafeRefArrayAccess.java).
- [Java21 ThreadMXBean](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
