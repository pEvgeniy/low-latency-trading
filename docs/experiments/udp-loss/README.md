# LLT-014.1 — Где теряются UDP datagrams

Используется существующий `UdpMarketDataLab`: FeedGenerator/FeedReceiver,
DatagramChannel, body24bytes, прежние encode/validation/metrics/pacing/drain.
Реализация расширения, tests и запуск — Codex по прямому запросу пользователя.
Новых dependencies, feed protocol или реализации receiver нет.

Выполнены40fresh measurement JVM; Linux25JUnit+4Python tests и Windows
clean build319tests PASS. [Результаты и выводы](analysis.md).

## План эксперимента

Гипотеза: если missing связаны с receive-buffer overflow, они должны совпадать
с receiver socket drops и ростом UdpRcvbufErrors. Большой buffer может уменьшать
потери, сохраняя больше очереди и увеличивая latency доставленных сообщений.
Не считать это объяснение подтверждённым, если counters не сходятся; проверить
attempted/sent/zero_sends/invalid, trailing missing и остаток socket queue.

| Scenario | Requested Java SO_RCVBUF | Rate | Sender vCPU | Receiver vCPU |
|---|---:|---|---:|---:|
| S1 | 64 KiB | 100K/s | 0 | 2 |
| S2 | 256 KiB | 100K/s | 0 | 2 |
| S3 | 1 MiB | 100K/s | 0 | 2 |
| S4 | 4 MiB | 100K/s | 0 | 2 |
| S5 | 256 KiB | unpaced | 0 | 2 |
| S6 | 4 MiB | unpaced | 0 | 2 |
| C1 | 256 KiB | 100K/s | 0 | 0 |
| C2 | 256 KiB | 100K/s | 0 | 2 |

100000 measurement messages на JVM. По5независимых JVM на конфигурацию,
сначала S1..S6 (30JVM), затем C1/C2 (10JVM), циклический порядок внутри групп.
Перед measurement в каждой JVM ровно2warmup: paced20000 либо unpaced100000,
как LLT-013.1. Warmup drain100ms, measurement drain300ms. Warmup получает те же
buffer и placement, что measurement. Одна JVM = один measurement run.
Flags -Xms256m -Xmx256m прежние. Не менять sysctl: сохранить текущие limits
перед/после suite и readback каждого socket. Если actual<requested — конфигурация
не достигнута, сравнивать как реально достигнутые buffers, не как4MiB по намерению.

Linux kernel SO_RCVBUF accounting удваивает настройку; Java NIO в Linux делит
getsockopt readback на2. CSV `rcvbuf` — Java readback, `kernel_rb` — raw rb из
`ss -u -a -n -m -e`. Сохраняются оба, они не являются двумя разными запросами.
Socket memory accounting включает служебную память, не только24bytes payload.

## Measurement window и diagnostics

`UdpMarketDataLab.run` имеет overload с requested buffer и lifecycle observer.
Старые run/CLI оставляют прежние defaults и CSV. Новый `UdpDiagnosticsLab`
использует этот же run, выводя READY/DONE и ожидая GO/ACK на stdin. Никаких
diagnostic processes, affinity calls, logging или новых allocations на сообщение.

1. Оба workers созданы, ожидают launch latch; socket открыт, трафика ещё нет.
2. На каждом READY wrapper находит Linux TID по FeedGenerator/FeedReceiver,
   вызывает os.sched_setaffinity(tid,{cpu}), проверяет sched_getaffinity и сохраняет
   TID/status/mask. Это делается для обеих warmup и measurement.
3. На READY M wrapper запускает `mpstat -P ALL 1`, снимает before nstat/softnet/
   socket/ss и посылает GO. Java начинает wall/process CPU clocks и открывает latch.
4. Sender timestamp — nanoTime перед encode/send; receiver — сразу после receive,
   до validation/decode, как прежде. Fixed-schedule pacing догоняет просроченные
   слоты, timestamp не включает опоздание к scheduled slot. Одна JVM/один clock.
5. После sender completion и300msdrain оба workers join. Java фиксирует wall/CPU,
   выводит DONE M и держит sockets открытыми. Wrapper снимает after snapshots,
   останавливает mpstat после следующего целого1sreport и посылает ACK.
   Sorting/output/diagnostic handshakes не входят в Java measurement clocks.

`before.nstat`/`after.nstat`: `nstat -az UdpInErrors UdpRcvbufErrors`, absolute
counters без history subtraction. `/proc/net/softnet_stat` сохраняется целиком;
первые3hex32fields — processed/dropped/time_squeeze. Дельты per-CPU, затем сумма,
с учётом uint32 wrap; дополнительные поля не интерпретируются, CPU count change
отклоняется. `kernel-delta.json` сохраняет per-CPU данные.

`/proc/net/udp` фиксирует receiver по local port и inode, drops и rx_queue;
`ss` подтверждает inode и kernel rb. После DONE sockets ещё существуют.
Socket-specific drops дают дополнительную проверку: nstat/softnet относятся
ко всему network namespace/guest и могут включать посторонний трафик.
Snapshots последовательны, не атомарны; traffic помещён между ними.

`timing.json` сохраняет UTC и monotonic timestamps начала mpstat, GO, DONE и
остановки, а before/after JSON — границы каждого snapshot. `mpstat.txt` содержит
секундные CPU reports. Последний report намеренно перекрывает конец measurement;
особенно в коротком unpaced run часть1sinterval — idle padding после DONE.
Это CPU context для отмеченного окна, не точный subsecond average. Java process
CPU в CSV относится к самому measurement+drain;100%=одинlogical CPU.

Wrapper/mpstat/main/compiler/GC threads наследуют mask1,3; только два feed workers
переносятся на0/2 либо0/0. Время установки affinity не входит в measurement.
Это guest vCPU affinity, не host physical core isolation. Все сценарии используют
одинаковую housekeeping scheme, отличную от старого whole-JVM mask0,2.
Результаты предыдущего задания нельзя попарно сравнивать как идентичный placement.

## Контракты и воспроизведение

Per-message код не менялся; hot-path state и buffers имеют одного владельца.
Launch latch/receiver-ready latch публикуют готовность, start/join — результат,
volatile done/doneAt — завершение sender, AtomicReference — failures.
Observer вызывается main thread вне трафика. Ошибка observer прерывает и join
workers; wrapper имеет protocol timeout и убирает собственные processes при сбое.
Decode/sequence O(1) на datagram, samples/seen O(N), sorting O(N log N) после окна.

```sh
./gradlew :trading-orderbook:testSchedulerLab --console=plain
python3 -B -m unittest discover -s docs/experiments/udp-loss -p test_run.py -v
./gradlew --stop
python3 -B docs/experiments/udp-loss/run.py docs/experiments/udp-loss/NEW-RUN
```

Runner рассчитан на4vCPU0..3; не менять mapping незаметно. Metadata содержит
source/test/runner/class SHA-256, kernel/JDK/CPU, git state и команды каждого run.
Pilot в validation отдельно от5measurement JVM на конфигурацию. CSV сохраняется
после каждого run, summary median/min/max/sum — после suite. Percentiles exact
nearest-rank только по delivered unique messages, без coordinated-omission
correction. Small N/fresh-JVM tails и VM noise не дают общего latency SLA.

Источники:
- [Linux UDP receive errors: kernel implementation](https://github.com/torvalds/linux/blob/master/net/ipv4/udp.c)
- [Linux softnet export: первые поля](https://github.com/torvalds/linux/blob/master/net/core/net-procfs.c)
- [Java21 SO_RCVBUF](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/StandardSocketOptions.html#SO_RCVBUF)
- [OpenJDK21 Linux SO_RCVBUF readback](https://github.com/openjdk/jdk21u/blob/master/src/java.base/unix/native/libnet/net_util_md.c)
