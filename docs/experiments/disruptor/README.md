# LLT-010.1 — LMAX Disruptor

Дата: 25 октября 2026. Реализация Codex по заданию пользователя;
не считается самостоятельной работой учащегося.
Исходный commit до изменений: `59c3abfe371ce602b80bc784ba09de0b7df45b1c`.

## Запуск

Java 21, Gradle Wrapper. В PowerShell при необходимости сначала:
`$env:JAVA_HOME = 'C:\Users\progg\.jdks\openjdk-21'`.

```powershell
.\gradlew.bat :trading-orderbook:testDisruptor
.\gradlew.bat :trading-orderbook:disruptorAllocation
.\gradlew.bat clean build
```

Allocation run запускать отдельно после correctness, без других нагрузок.
`testDisruptor` входит в `check`/`build`, allocation task запускается только явно.
Disruptor 4.0.0 закреплён для лабораторных source sets и, после добавления
прикладного pipeline, для main. Доменный код стакана Disruptor не использует.

## Прикладная реализация в main

По дополнительному запросу создан пакет `src/main/java/org/hft/marketdata`:

- `QuotePipeline` владеет Disruptor, файловым журналом и тремя consumer threads.
- `QuotePublisher` — thread-confined publisher одного источника, сам назначает
  непрерывный localSequence с нуля. Один источник — один producer thread.
- `QuoteEvent` — четыре long-поля, slots заранее выделяются фабрикой Disruptor.
- `JournalHandler` записывает реальные входные данные в новый бинарный файл.
- `ValidationHandler` проверяет непрерывность sequence и нормализованные цены.
- `StrategyHandler` хранит последние валидные котировки двух источников одного
  инструмента и вычисляет общий best bid/ask и количество crossed observations.

```powershell
.\gradlew.bat :trading-orderbook:quotePipelineDemo
```

Demo wiring находится в `disruptorLab/QuotePipelineDemo`, использует прикладные
классы main. Два синтетических источника публикуют по10000 котировок; файл создаётся
в `trading-orderbook/build/quote-journals`, путь печатается после shutdown.
Прогон: journaled=processed=20000,rejected=0,bestBid=10101,bestAsk=10100.
Crossed count зависит от межпоточного interleaving и не является числом сделок.

Journal format: последовательные записи по40bytes, BIG_ENDIAN, пять long:
`ringSequence, producerId, localSequence, bid, ask`. Новый запуск требует новый файл:
`CREATE_NEW` не позволяет затереть предыдущую сессию. Direct ByteBuffer переиспользуется,
частичные FileChannel writes обрабатываются циклом. В конце batch выполняются flush
и `force(false)` до возврата Journal handler; processor подтверждает batch после этого.
Strategy ждёт и Journal, и Validation, поэтому не обрабатывает ещё не подтверждённый batch.
Семантика force — по [Java21 FileChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html#force(boolean)).
Checksums, journal versioning, rotation и crash recovery здесь не реализованы;
после аварии возможна неполная последняя запись. Это ещё не production storage engine.

Validation не мутирует общий payload: записывает accept/reject в отдельный slot array.
Единственный writer — Validation, Strategy видит решение через dependency barrier;
gating по Strategy защищает decision slot от преждевременного повторного использования.
Проверка цены сохраняет учебный контракт bid>0,ask=bid+1 с защитой от overflow.
Такая фиксированная ширина spread не является универсальным правилом market data.
Невалидная цена остаётся в журнале и не меняет последнее валидное состояние Strategy.
Gap/duplicate source sequence или I/O failure останавливает pipeline с ошибкой;
продолжения на недостоверном feed нет. Recovery/staleness timeout требуют отдельного этапа.

Закрытие прекращает приём, ждёт уже начатые публикации и drain Strategy, затем halt,
join и close file. In-flight publications учитываются AtomicInteger, чтобы close
не пропустил Producer между проверкой admission и claim. После claim slot всегда
публикуется; stalled full-buffer retries наблюдают close/failure/interruption.
На аварийном пути shutdown ограничен timeout с дополнительной1s cleanup grace,
interruption/close channel используются для отмены I/O. Сбой не выдаёт успешный result.
После нормального close `result()` возвращает immutable snapshot; live чтения
mutable strategy state наружу нет. Результаты публикуются через join и synchronized API.

На событие: Journal/Validation O(1), Strategy O(sources), здесь sources=2.
Память ограничена capacity и числом источников. В main нет latch, allocation counters
или completion stamps из correctness harness. Вызовы I/O и admission atomics имеют
собственную стоимость; allocation/throughput результаты лабораторного pipeline
на main не переносятся. Для прикладной версии новых performance claims нет.

Прикладные tests проверяют реальный бинарный replay4096событий с двух threads,
rejection без изменения Strategy, отказ затирать файл, пустой/idempotent close,
конкурентное закрытие активного Publisher и sequence gap.
Полный clean build после добавления main успешен:254JUnit executions,failures0;
[шесть новых main tests](main-correctness.xml).

## Контракт и владение

Два Producer, capacity 1024, `ProducerType.MULTI`, `BusySpinWaitStrategy`.
Фабрика заранее создаёт 1024 mutable `QuoteEvent`, каждый с четырьмя long-полями.
Один Producer владеет slot между claim и publish, записывает все четыре поля.
После publish три Handler только читают payload и не сохраняют ссылку на событие.
Каждый Producer публикует свои localSequence последовательно с нуля.
Глобальный порядок между Producer определяется claim, заранее не фиксируется.

Три отдельных EventHandler: Journal и Validation получают каждое событие,
Strategy зависит от обоих через `handleEventsWith(journal, validation).then(strategy)`.
Journal здесь проверяет событие и записывает completion stamp в память;
файлового журнала, fsync и торговой логики нет.

На каждый Handler — собственные next[producer], count и массив completed[1024].
Каждый slot stamp содержит полный ring sequence, чтобы отличать поколения slot.
Strategy проверяет оба stamp до обработки. Никаких общих `counter++` нескольких writers.
Строгое равенство ожидаемого localSequence, точные конечные counts по каждому Producer
и проверка глобального sequence выявляют пропуски и дубликаты без event-sized seen array.
Payload проверяется и по `ask == bid + 1`, и по ожидаемому bid от ID/sequence.

Producer использует `tryNext()` с retry/`Thread.onSpinWait()`: при заполнении ждёт,
периодически наблюдая ошибку Consumer или interruption, без потери события.
`InsufficientCapacityException` в этой версии — переиспользуемый singleton.
После claim нет fallible callback, publish выполняется в finally.
Ошибка обработчика сохраняется в AtomicReference и останавливает его processor;
run завершается ошибкой, а не успешным отчётом с частично обработанными данными.
Ожидания ограничены timeout; finally освобождает gate, halt/interrupt и join workers.

## Happens-before и сложность

В Disruptor 4.0.0 payload write предшествует release publication availability flag;
Consumer проверяет availability через acquire. BatchEventProcessor после возврата
Handler публикует собственный sequence. Barrier Strategy читает sequences обоих
предшественников, поэтому plain completed[] доступны Strategy через эту зависимость.
Штампы не являются дополнительной синхронизацией, которая могла бы скрыть ошибку графа.
Producer gating по конечному Strategy не даёт повторно занять slot раньше завершения
всего графа. Completion может публиковаться целым batch, поэтому gating бывает
консервативнее завершения отдельного onEvent.

Основной поток читает plain handler results только после join, Producer allocation
arrays — после join Producer. Для live test observations используются Disruptor sequences,
CountDownLatch и отдельный AtomicLong entry marker Strategy; marker включён только с gate.
Захват slot содержит CAS contention и ожидание capacity: верхней границы количества retries
нет. Заполнение payload и обработка одного события — O(1), вспомогательная память —
O(capacity + producers) при фиксированных трёх Handler, независимо от длины replay.
BusySpin расходует CPU во время ожидания; latency/CPU эффективность здесь не измерялись.

## Correctness и Slow Consumer

Полный `clean build` успешен: 248 JUnit executions, failures 0, включая 5 новых.
Новые тесты: failures/errors/skipped 0, [JUnit XML](correctness.xml).
Основной replay: два настоящих Producer
threads, по 110000 событий, каждый Handler получил 220000; многократный wrap-around.
Отдельный тест повреждённого payload проверяет распространение ошибки и завершение threads.

Три детерминированных сценария блокируют по очереди Journal, Validation и Strategy
на sequence 0 до обработки/подтверждения. Управляющий поток публикует sequence 0,
дожидается entered latch и прогресса независимых Handler, заполняет остальные 1023 slot.
При остановленном Journal Validation завершает sequence 0 и затем весь доступный buffer.
До release entry marker Strategy равен -1, его processor sequence также -1.
После заполнения 100 вызовов tryNext отказывают; cursor остаётся 1023,
remainingCapacity = 0, payload slot 0 сохранён. Это проверка capacity без sleep
и без предположений о планировании заблокированного Producer thread.
После release обрабатываются первые 1024 события и ещё 1024 от второго Producer,
все slots переиспользуются, конечные counts каждого Handler = 2048.
В slow-сценарии публикации управляются одним test thread; конкурентные Producer
проверяются отдельно основным replay.

```text
Slow Consumer:
  Gating respected: yes
  Buffer overwrite: no
  Recovery after release: yes
```

## Локальное измерение allocations

Windows 11 amd64, OpenJDK 21+35-2513, default GC/JVM settings, без affinity.
Одна JVM, пять sequential trials с новыми pipeline/workers. В каждом trial на каждом
Producer 500000 warmup + 1000000 measured events. Те же worker threads проходят
warmup и measurement; warmup полностью drained до освобождения measurement gate.
ThreadMXBean capability проверяется, counter явно включается, отрицательные значения
считаются ошибкой. Вызовы counter предварительно прогреваются на каждом worker.

Producer delta охватывает measured publication loop с заполнением payload, retries,
failure/interruption checks. Consumer baseline снимается после последнего warmup
onEvent, final counter — после последнего measured onEvent; включает ожидание,
межсобытийный dispatch и audit/stamp, исключает окончательный возврат последнего
callback, shutdown и последующий reporting. В measurement нет gate/AtomicLong instrumentation.
Initialization, threads, массивы, event factory, CountDownLatch barriers Producer,
форматирование отчёта и management thread вне Producer hot-path interval.

| Метрика | Результат каждого из пяти trials |
|---|---|
| Journal / Validation / Strategy processed | 3000000 / 3000000 / 3000000, включая warmup |
| Measured events на Handler | 2000000 |
| Lost / duplicates / producer-order / dependency violations | 0 / 0 / 0 / 0 |
| Producer allocation delta, bytes | [0, 0] |
| Consumer allocation delta, bytes, Journal/Validation/Strategy | [0, 0, 0] |

Raw output: [allocation-run.txt](allocation-run.txt).
Наблюдение: внутри указанных warmed intervals аллокации рабочих потоков не обнаружены.
Это не утверждение об отсутствии allocations всей JVM, initialization или всех
возможных workloads/JDK. Throughput, latency и сравнение с MPSC не выполнялись.

## Первоисточники

- [LMAX user guide: preallocation, dependency graph и gating](https://lmax-exchange.github.io/disruptor/user-guide/).
- [Disruptor 4.0.0 sources](https://github.com/LMAX-Exchange/disruptor/tree/4.0.0/src/main/java/com/lmax/disruptor):
  MultiProducerSequencer, Sequence, ProcessingSequenceBarrier и BatchEventProcessor.
- [Java 21 ThreadMXBean: thread allocation counters](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
