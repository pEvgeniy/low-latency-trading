# LLT-013.2 — TCP Market Data Stream Decoder

Реализация и tests созданы Codex по прямому запросу. Существующий schedulerLab,
Java 21, без новых dependencies; OrderBook и UDP baseline не меняются.

Linux:23schedulerLab tests PASS, включая9TCP; Windows clean build317tests PASS.
Завершены30fresh JVM, по5на каждый из6сценариев.
[Результаты, диапазоны и ограничения](analysis.md).

## Wire и decoder

BIG_ENDIAN, frame = int32 bodyLength (строго 24) + прежнее UDP body:
int64 sequence, int64 sendNanoTime, int32 priceTicks, int32 quantity. Итого 28 bytes.
Length не включает собственные 4 bytes. Sequence начинается с 1; price/quantity >0.
Timestamp может иметь любой знак. Никакого resync после protocol error.

`StreamingFrameDecoder.accept` потребляет readable range ByteBuffer, допускает
пустые вызовы, любой split prefix/body и много frames в одном вызове. Один heap
buffer 28 bytes на decoder; накопление сначала до 4, проверка length, затем до 28.
Не выделяет память пропорционально входной length. Callback получает primitives.
На штатном message path нет new, boxing, slice, коллекций или message objects;
tx28/rx8192 direct buffers и массив latency выделяются до запуска workers.
Это свойство собственного кода, не измеренное утверждение zero-GC всей JVM/NIO.

`endOfInput` успешен только между frames, включая пустой поток. Любой неполный
prefix/body даёт EOFException. Protocol/callback error и EOF завершают decoder;
повторное использование запрещено. Session отдельно сверяет received с известным
count: EOF между frames не доказывает доставку всего ожидаемого потока.
Sequence validation требует строго следующий ID, до изменения metrics; duplicate,
gap, out-of-order, extra frame, плохие поля/timestamp завершают run с ошибкой.

Стоимость decoder O(input bytes), память O(1); metrics O(N), sorting O(N log N)
после измерения. Decoder/metrics/buffers имеют одного владельца и не thread-safe.
Thread.start публикует подготовленные объекты, join публикует worker results.
Общий failure — AtomicReference. Sender и receiver не делят mutable buffers.

## Blocking loopback и lifecycle

ServerSocketChannel/SocketChannel, IPv4 127.0.0.1, два platform workers одной JVM.
`writeFully` продолжает с текущей position после partial/zero write до полного
frame; IOException/interrupt завершает run. После последнего frame shutdownOutput
даёт receiver EOF. Общий bounded deadline в supervisor и закрытие/interrupt channels
разблокируют I/O при timeout/failure; workers join до возврата. Socket setup вне
измеряемого интервала. Запрашиваются SO_SNDBUF/SO_RCVBUF 1 MiB, реальные значения
записаны в CSV. Baseline TCP_NODELAY=true; эксперимент false с теми же 28 bytes.

## Timestamp и нагрузка

Sender nanoTime непосредственно перед encode prefix/body соответствующего frame,
до первого write, после ожидания scheduled slot. Receiver nanoTime после получения
всех 28 bytes и чтения четырёх primitive fields, до validation/metrics callback.
Delay включает encode, partial writes/backpressure, kernel transport, scheduling,
ожидание полного frame и decoding. Для нескольких frames в одном read каждый
имеет свой timestamp завершения decode. Разность nanoTime одной JVM; разные JVM
и clock synchronization здесь не сравниваются.

UDP оставлен прежним: sender перед encode/send, receiver сразу после receive,
до decode. Поэтому сравнение — два application paths; точки окончания отличаются
на decode. UDP body24, TCP frame28. UDP nonblocking busy receiver против blocking
TCP. Эти различия, UDP losses и CPU/drain следует учитывать при сравнении.

Pacing прежний: fixed schedule, park при remaining>100us, иначе spin. Просроченные
слоты догоняются: возможны bursts; latency не включает опоздание к scheduled slot.
100000 сообщений, две warmup по 20000 на той же частоте, один measurement/JVM.
5 fresh JVM для каждого из 6 сценариев: UDP/TCP true/TCP false × 10K/100K msg/s.
Порядок циклически меняется, прогоны последовательные, JVM affinity 0,2, flags
-Xms256m -Xmx256m как у UDP. Это VM loopback, не bare-metal/network benchmark.
Nearest-rank p50/p90/p99/p99.9/max exact samples; UDP только delivered unique samples.
CPU = process CPU / wall, 100%=один logical CPU; UDP wall включает 300ms drain,
TCP до EOF/joins. Внешний runner timeout75s; tests/build не параллельны измерениям.

## Воспроизведение на Linux

```sh
./gradlew :trading-orderbook:testSchedulerLab --console=plain
# После окончания tests и остановки Gradle daemon:
./gradlew --stop
python3 docs/experiments/tcp-market-data/run.py docs/experiments/tcp-market-data/NEW-RUN
```

Runner сохраняет commands/stdout/stderr/exit, source/class SHA-256, environment,
CSV и summary median/min/max пяти JVM. Summary percentile medians не являются
percentiles объединённого потока. Тесты: один набор257frames, chunks1/2/3/7/28/29/
8192 и seeded arbitrary; все поля/порядок/count, EOF на offsets0..56, malformed
lengths, sequence/payload/timestamps, terminal callback failure, forced partial/
zero writes, настоящий blocking loopback с обоими NODELAY settings.

Гипотеза эксперимента: NODELAY может менять batching и latency; заранее заданного
победителя нет. Совпадающие диапазоны и нестабильные tails не доказывают эффект.
По timestamps нельзя приписать задержку только Nagle, ACK или retransmission:
для причинного вывода нужны отдельные kernel/packet observations.

Первичные источники:
- [Java21 SocketChannel: read/write и blocking I/O](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/SocketChannel.html)
- [Java21 TCP_NODELAY](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/StandardSocketOptions.html#TCP_NODELAY)
- [System.nanoTime: elapsed time одной JVM](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime())
