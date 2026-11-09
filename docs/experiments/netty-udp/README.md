# LLT-015.2 — Netty UDP против Java NIO SELECTOR

Один инструмент, один receiver thread, синхронный primitive consumer. Книга не
вызывается. Реализация выполнена Codex по прямому запросу пользователя.
Java 21; `io.netty:netty-transport:4.2.20.Final` и его transitive buffer/common/resolver.
Дополнительных native transports нет. Основной код лабораторной находится в
`trading-labs/transport/network/src/main/java/org/hft/experiments/netty`.

## Контракт

Согласованный LLT-015.1 `Event40`: BIG_ENDIAN, sequence@0 long,
timestamp@8 long, orderId@16 long, priceTicks@24 long, quantity@32 int,
type@36 byte, side@37 byte, reserved@38 short. Только ADD=1, BUY=1/SELL=2,
reserved=0, положительные sequence/id/price/quantity. Для bounded run sequence
принадлежит `[1,count]`, age находится в `[0,30s]`; timestamp — тот же JVM nanoTime.
Это учебный protocol, не ITCH.

`DatagramDecoder` принадлежит одному receiver thread. Внешние getters/counters
читаются только после join (NIO) или completion EventLoop task, отключающего autoRead
(Netty). Primitive consumer вызывается синхронно на этом же потоке и не должен
блокировать. Передачи `ByteBuf`/`ByteBuffer` или создания `BookEvent` нет.

Сначала проверяются length и все fields; invalid не меняет sequence state.
`received` — число валидных пакетов, включая duplicates; duplicate не вызывает
consumer. Out-of-order — первое получение ID ниже high-water mark, такой пакет
доставляется consumer. `missing=count-unique` включает gaps и отсутствующий tail;
поздний пакет закрывает missing. Для этих bounded diagnostics выделяется seen[count+1].
Это наблюдение последовательности, без STALE/recovery и без L3 integration.
Consumer exception терминален: failure публикуется через AtomicReference,
channel закрывается; счётчики observation уже продвинуты, delivery не подтверждён.
Retry/rollback внешнего consumer не обещается.

Decode/sequence check — O(1), массивы seen и latency — O(count), сортировка
после measurement — O(unique log unique). Instance не thread-safe; один владелец
и явная публикация заменяют concurrent access. Sender и receiver обмениваются
только datagrams, failure — через AtomicReference. NIO ready latch публикует initial
counters, join публикует финальное состояние; Netty Future.get публикует результаты
после исполнения EventLoop task. Ни один mutable buffer не уходит в другой поток.

## ByteBuf lifetime

Bootstrap + `NioEventLoopGroup(1)` + IPv4 `NioDatagramChannel`,
`PooledByteBufAllocator.DEFAULT`, один `NettyDatagramHandler`.
`SimpleChannelInboundHandler<DatagramPacket>` использует autoRelease; собственных
retain/release в handler нет. Освобождение происходит в finally родительского handler
после normal decode, invalid input и consumer exception. Callback видит только значения.
Полученный buffer вмещает 41 байт: datagram длиной больше 40, в том числе усечённый
2048-byte пакет, не может выглядеть валидным 40-byte сообщением.

EmbeddedChannel tests проверяют `refCnt()==0` на success, всех invalid branches и
exception, чтение с readerIndex=3, обе последовательности decoder, suppression
duplicates, empty input и поздние пакеты. Реальный loopback test проверяет short/oversized
datagrams и выполнение callback на EventLoop. Освобождение buffers не означает
немедленного возврата allocator arenas операционной системе. Ref-count tests проверяют
пройденные пути, а не доказывают отсутствие любой возможной утечки при любой нагрузке.

`NioEventLoopGroup` deprecated в Netty 4.2; оставлен по явному условию задания.

## Воспроизведение

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4' # либо свой JDK21
.\gradlew.bat clean build :trading-labs:prepareNettyUdpComparison
powershell -NoProfile -File docs/experiments/netty-udp/run.ps1
```

Runner Windows запускает каждый mode/rate/fork в отдельной JVM напрямую, без Gradle
в измеряемом процессе. По умолчанию 3 JVM на configuration, 2×1s warmup, 5s traffic,
300ms drain. Порядок NIO/Netty меняется между forks. Новый OutputDir обязателен для
повтора. `-AffinityMask 15` ограничивает **все** JVM threads одинаковыми logical CPUs
0–3; роли sender/receiver по отдельным ядрам не закрепляются. Это локальный desktop
experiment, не повтор Linux VM placement из LLT-014.2. Native CPU topology здесь
не измеряется. Установленная process affinity действует до warmup/measurement.

Оба receiver — connected IPv4 UDP loopback. Один sender: preallocated direct40,
absolute-time schedule, park при remaining>100µs и spin иначе. Timestamp ставится
перед encode/send; endpoint — вход в primitive consumer после decode/validation,
до записи latency/checksum. Общий endpoint включает transport, scheduling,
pipeline, decode и sequence validation. Время ожидания до sender timestamp
в latency не входит: delayed sender может отправлять catch-up bursts, что следует
проверять по actual send rate. Quantiles — nearest-rank по unique delivered packets;
потерянным пакетам latency не назначается.

NIO branch переносит connected `read()` + Selector/drain из LLT-014.2 в общий
40-byte harness. Его исторический 24-byte benchmark и CLI не меняются. Direct rx41
переиспользуется. Для валидной нагрузки цикл тот же; NIO read()==0 не различает
empty datagram и отсутствие данных. Empty input проверен через EmbeddedChannel;
JDK connected write(empty) в этом окружении не послал datagram, поэтому network
test использует non-empty packets. Общий decoder отвергает empty input.

Одинаковы payload, sender, checksum consumption, sequence policy, process affinity,
SO_RCVBUF/SO_SNDBUF=1MiB, drain и latency endpoints. Для Netty сохранены стандартные
read batching/selector policies: стоимость и поведение этой инфраструктуры входят
в результат. Heap/direct/pooling A/B здесь нет.

Send throughput = successful sends / first-send-schedule→sendEnd;
receive throughput = unique delivered / first-send-schedule→last callback.
CPU window включает traffic, drain и stop barrier, исключает transport setup,
warmup, teardown и сортировку. Process CPU% = process CPU / wall ×100, может быть >100.
Receiver CPU — ThreadMXBean CPU delta NIO worker либо EventLoop; generator CPU
снимается отдельно. Для двух transport небольшие stop-boundary costs различаются.

Allocation profiling: `com.sun.management.ThreadMXBean.getThreadAllocatedBytes`
на receiver thread до/после traffic+drain. Это JVM estimate heap bytes потока на received
datagram, включая Netty wrappers и framework work, с небольшим boundary overhead.
Это **не** JMH `gc.alloc.rate.norm`, не sampled allocation JFR estimate и не direct
memory bytes; не включает allocations sender, других threads или arena native memory.
API описывает эти bytes как approximation. Counter accounting включён одинаково
в обеих конфигурациях, без per-packet polling.
CPU/process allocations всего процесса не выводятся как decoder-only cost.

Runner сохраняет CSV каждого run, stderr, aggregate CSV, environment, JDK version,
git status/HEAD и SHA-256 sources; проверяет checksum при missing=0, count accounting и
actual socket buffers. Missing/zero sends сохраняются как измеренный результат;
inconsistent counters/configuration вызывают остановку с сохранением raw.
Результаты и ограничения: [analysis.md](analysis.md).

## Первоисточники

- [SimpleChannelInboundHandler: autoRelease](https://netty.io/4.2/api/io/netty/channel/SimpleChannelInboundHandler.html).
- [PooledByteBufAllocator](https://netty.io/4.2/api/io/netty/buffer/PooledByteBufAllocator.html).
- [JDK21 ThreadMXBean allocation accounting](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
