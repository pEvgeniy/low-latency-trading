# LLT-015.1 — Event decoding

Небольшая лабораторная, реализована Codex по прямому запросу. Существующие UDP/TCP
сообщения имеют размер 24 байта. Для этого задания пользователь отдельно согласовал
новый учебный ADD-формат на 40 байт; это не ITCH и не универсальный L3 wire protocol.

| Offset | Поле | Тип / контракт UDP adapter |
|---|---|---|
| 0 | sequence | long, 1..expectedCount |
| 8 | timestamp | long, System.nanoTime sender; проверяется разность, знак timestamp произвольный |
| 16 | orderId | long > 0 |
| 24 | priceTicks | long > 0 |
| 32 | quantity | int > 0, расширяется до long в BookEvent.Add |
| 36 | eventType | byte, ADD=1 |
| 37 | side | byte, BUY=1 / SELL=2 |
| 38 | reserved | short, 0 |

Byte order: BIG_ENDIAN. Decoder использует absolute reads относительно переданного
offset, не меняет position/limit. Общие framing checks: non-null, byte order,
неотрицательный offset и полные 40 байт в limit. Domain validation в decoder отсутствует:
даже отрицательные значения декодируются без изменения битового представления.
UDP adapter отдельно проверяет длину, значения, timestamp и ADD/side/reserved до callback.

## Сравнение

| Вариант | Buffer | Decoder |
|---|---|---|
| A_heapPrimitive | heap | reusable primitive fields, absolute reads |
| B_directPrimitive | direct | тот же PrimitiveEventDecoder |
| C_directFlyweight | direct | reusable FlyweightEventDecoder.wrap(buffer, offset) + getters |

Все варианты читают восемь полей ровно один раз и передают каждое в JMH Blackhole.
Измеряется decode + framing checks + loop + consumption. Primitive decoder сохраняет
поля в reusable instance, flyweight сохраняет buffer/offset и читает байты в getters.
JIT может inline getters и устранить промежуточные stores; это допустимая оптимизация.
Blackhole сохраняет наблюдаемость каждого поля, предотвращая удаление неиспользуемых
чтений. Расходы Blackhole входят во все варианты; это не чистая аппаратная load latency.

1024 сообщения (40 KiB на buffer), deterministic seed 20261106, идентичные bytes heap/direct.
Генерация, allocate/allocateDirect и создание decoder происходят в Setup(Level.Trial).
Setup независимо проверяет ожидаемые значения каждого поля во всех A/B/C.
В timed loop нет sockets, Random, encode, domain validation, новых wrappers или BookEvent.
OperationsPerInvocation(1024): ops/s означает events/s, gc.alloc.rate.norm — B/event.
Scope.Thread, один thread; 3 sequential forks, 5×1 s warmup + 5×1 s measurement,
JMH 1.37 GC profiler. Никаких дополнительных JVM flags.

Гипотеза: reusable decoding даст малые allocations у всех A/B/C; direct/flyweight
не обязаны давать выигрыш throughput. Сравниваем средние и JMH confidence intervals.
Если интервалы перекрываются, убедительный ranking не заявляем. Даже наблюдаемый
выигрыш ограничен этим workload/JDK/машиной и не обосновывает production migration.

## Проверка и запуск

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat clean build :trading-orderbook:jmhClasses --console=plain
# Только после завершения tests; для повторения выбрать новую output directory.
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.EventDecodingBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/event-decoding/run-002' --console=plain
```

Correctness tests входят в :trading-orderbook:testSchedulerLab и clean build:
восемь полей на heap/direct, unaligned/nonzero offsets, signed boundary values,
limit vs capacity, invalid offset/null/order, повторное использование и aliasing.
Failed decode/wrap при нарушении framing сохраняет предыдущее состояние decoder.
Независимые fixtures пишутся непосредственно через putLong/putInt/put/putShort.

UdpAddEventTest запускает **существующий** UdpMarketDataLab receiver в отдельном
40-byte режиме runAddEvents: два loopback datagrams → direct buffer → flyweight →
validation → Consumer<BookEvent>. Проверяет точные detached Add обоих side и всех
domain fields; некорректные длины/поля не вызывают handler. Buffer SIZE+1 обнаруживает
oversized datagrams, включая truncation. Исторический 24-byte CLI сохранён.
Это smoke integration, не новый сетевой benchmark, не проверка recovery или надёжности UDP.
Callback получает тот же тип, что принимает OrderBook.apply(BookEvent); книга не создаётся.
Новые виды L3-событий и изменение состояния книги остаются на конец Stage 5.

## Владение и сложность

Оба decoder — O(1) времени и дополнительной памяти на событие, mutable и не thread-safe.
В benchmark каждый worker владеет своим state. Primitive fields — копия значений
до следующего decode. Flyweight — borrowed view: после wrap/read запрещена конкурентная
перезапись; getters читаются до следующего wrap и до переиспользования buffer.
Изменение bytes/limit/order после wrap меняет наблюдаемый результат либо вызывает ошибку.
Для передачи в другой поток нужен detached snapshot или отдельный lifetime protocol.

В UDP один receiver владеет buffer/decoder и синхронно вызывает handler. Immutable
BookEvent.Add не удерживает buffer. Тест читает receiver-owned list только после join:
завершение receiver happens-before чтением результата; существующие ready/done/failure
gates остаются в UdpMarketDataLab. Handler exceptions завершают run через failure path.
UDP adapter создаёт Add на событие; эта allocation не входит в decoder JMH.

Результаты: [analysis.md](analysis.md), raw: [JMH log](run-001/jmh.txt),
[JSON](run-001/results.json). Direct allocation/cleaner/native memory не входят
в steady-state B/event; рабочий набор небольшой и переиспользуется из cache.
Windows desktop, без affinity/CPU isolation; это локальный microbenchmark, не E2E latency.

Первоисточники:

- [Java 21 ByteBuffer: absolute reads, byte order, direct buffer contract](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html).
- [OpenJDK JMH sample 09: consumption всех результатов через Blackhole](https://github.com/openjdk/jmh/blob/master/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_09_Blackholes.java).
