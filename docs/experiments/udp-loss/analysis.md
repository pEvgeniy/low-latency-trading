# LLT-014.1 — UDP receive-buffer loss, Linux VM, 6 ноября 2026

В новых измерениях все missing объясняются потерями на receive socket:
**в каждом из40runs missing = ΔUdpRcvbufErrors = ΔUdpInErrors = Δsocket drops**.
При этом attempted=sent=count, zero_sends/invalid/duplicates/out-of-order0,
конечная rx_queue0 и softnet dropped0. Это существенно сильнее одного наблюдения
gap в application sequence.

Предыдущие LLT-013 runs не имели таких counters: строго доказать причину каждого
из исторических missing задним числом невозможно. Здесь воспроизведён механизм
потерь на том же UDP path с управляемыми buffer/placement и измеренными counters.

![Потери и распределение p99 пяти JVM](results.png)

## Среда и методика

VirtualBox LLT-Linux, Ubuntu kernel7.0.0-42-generic,4vCPU, MemTotal8127372kB,
guest CPU model Intel Core i5-13600KF, OpenJDK21.0.12.1; sysstat12.6.1.
Нагрузка IPv4 loopback, два platform workers одной JVM, body24bytes, flags
-Xms256m -Xmx256m. Sysctl не менялись, before/after идентичны:
rmem_max4194304, rmem_default212992, wmem_max4194304. Это исходная конфигурация
данной VM, не утверждение о defaults всех Linux distributions.

30fresh measurement JVM дляS1..S6 и10дляC1/C2. Каждая отправляет100000сообщений
после прежних2warmup:20000при100K/s либо100000unpaced. Buffer и placement одинаковы
в warmup/measurement. Порядок сценариев циклически меняется, C1/C2 чередуются.
Все40exit0; отдельный pilot в validation не входит в результаты.

FeedGenerator закреплён наvCPU0, FeedReceiver наvCPU2; толькоC1 использует0/0.
Wrapper, mpstat и остальные JVM threads наследуют mask1,3. В
`affinity.json` каждого run есть TID, actual mask и `/proc/TID/status` дляW1/W2/M.
Проверены все120stages. Guest affinity не гарантирует host physical placement.

На measurement READY оба workers ждут latch, socket уже открыт. Wrapper снимает
before counters и даёт GO. После sender completion/300msdrain и join workers
Java фиксирует CPU/wall и сообщает DONE, сохраняя socket до after snapshots.
Таким образом, warmup и counter collection исключены из measurement traffic/CPU.
Sender nanoTime — перед encode/send, receiver — сразу после receive, до decode,
как раньше. Latency не включает опоздание к scheduled slot; pacing догоняет
просроченные слоты bursts. Sampling — только delivered unique messages.

`mpstat -P ALL 1` покрывает GO..DONE; timestamps записаны в `timing.json`.
Секундные reports перекрывают границы, последний может включать idle padding,
особенно для короткого unpaced measurement. Их Average не выдаётся за точный
subsecond average. CPU в таблицах — Java process CPU / measurement wall,
включает300msdrain,100%=одинlogical CPU, не включает wrapper/mpstat.

## Реально достигнутые buffers

Все5JVM каждой конфигурации достигли запрошенного Java readback; clamped runs нет.

| Scenario | Requested | Java actual SO_RCVBUF | Kernel actual rb | Load | Sender/receiver vCPU |
|---|---:|---:|---:|---|---|
| S1 | 64 KiB | 64 KiB | 128 KiB | 100K/s | 0/2 |
| S2 | 256 KiB | 256 KiB | 512 KiB | 100K/s | 0/2 |
| S3 | 1 MiB | 1 MiB | 2 MiB | 100K/s | 0/2 |
| S4 | 4 MiB | 4 MiB | 8 MiB | 100K/s | 0/2 |
| S5 | 256 KiB | 256 KiB | 512 KiB | Unpaced | 0/2 |
| S6 | 4 MiB | 4 MiB | 8 MiB | Unpaced | 0/2 |
| C1 | 256 KiB | 256 KiB | 512 KiB | 100K/s | 0/0 |
| C2 | 256 KiB | 256 KiB | 512 KiB | 100K/s | 0/2 |

Linux raw buffer accounting удваивает запрос; OpenJDK Linux readback делит его
на2. Поэтому4MiBвJava и8MiBвss не означают обход rmem_max. Socket memory включает
служебные структуры, а не только payload. См.
[OpenJDK NET_GetSockOpt/NET_SetSockOpt](https://github.com/openjdk/jdk21u/blob/master/src/java.base/unix/native/libnet/net_util_md.c).

## Application metrics

Totals — по5JVM/500000messages на строку. Rates и latency/CPU ниже — медианы
пяти независимых JVM, не распределение объединённого потока. Attempted=sent500000
для каждой строки; duplicates/out-of-order/invalid/zero_sends0 во всех runs.

| Scenario | Received unique total | Missing total | Missing % | Median send msg/s | Median receive msg/s |
|---|---:|---:|---:|---:|---:|
| S1 | 498742 | 1258 | 0,2516 | 100000,852 | 99911,836 |
| S2 | 500000 | 0 | 0 | 100000,866 | 100000,837 |
| S3 | 500000 | 0 | 0 | 100000,860 | 100000,835 |
| S4 | 500000 | 0 | 0 | 100000,863 | 100000,839 |
| S5 | 499321 | 679 | 0,1358 | 678962,602 | 678961,837 |
| S6 | 500000 | 0 | 0 | 649938,574 | 649937,268 |
| C1 | 255156 | 244844 | 48,9688 | 99974,432 | 52760,684 |
| C2 | 500000 | 0 | 0 | 100000,862 | 100000,835 |

Median receive rate не выводится из total received и median wall: это медиана
пяти rates, поэтому при редком loss она может быть почти равна send rate.

| Scenario | p50 us | p99 ms | p99.9 ms | max ms | Process CPU % | p99 min..max, ms |
|---|---:|---:|---:|---:|---:|---|
| S1 | 1,589 | 0,172 | 1,078 | 1,976 | 176,020 | 0,142..0,676 |
| S2 | 1,591 | 0,155 | 0,681 | 1,507 | 176,819 | 0,054..0,217 |
| S3 | 1,593 | 0,189 | 1,138 | 1,873 | 177,567 | 0,083..0,253 |
| S4 | 1,606 | 0,234 | 0,851 | 1,788 | 177,546 | 0,104..4,851 |
| S5 | 1,557 | 0,080 | 0,381 | 1,231 | 133,391 | 0,036..0,475 |
| S6 | 1,579 | 0,361 | 1,173 | 1,725 | 133,733 | 0,126..5,628 |
| C1 | 3813,864 | 10,849 | 11,206 | 11,252 | 99,583 | 10,489..25,620 |
| C2 | 1,583 | 0,225 | 0,987 | 2,266 | 176,786 | 0,086..0,462 |

S1 missing по JVM:0,151,1018,0,89. S5:0,679,0,0,0.
C1:55637,45466,53722,46520,43499. В остальных конфигурациях каждый run missing0.

## Kernel metrics

Ниже суммы **дельт measurement windows**, без warmup. Для каждого run, а не только
для этих сумм, проверено равенство всех четырёх loss counters.

| Scenario | ΔUdpRcvbufErrors | ΔUdpInErrors | Receiver Δdrops | Softnet Δdropped | Softnet Δtime_squeeze |
|---|---:|---:|---:|---:|---:|
| S1 | 1258 | 1258 | 1258 | 0 | 50 |
| S2 | 0 | 0 | 0 | 0 | 64 |
| S3 | 0 | 0 | 0 | 0 | 80 |
| S4 | 0 | 0 | 0 | 0 | 81 |
| S5 | 679 | 679 | 679 | 0 | 29 |
| S6 | 0 | 0 | 0 | 0 | 36 |
| C1 | 244844 | 244844 | 244844 | 0 | 23 |
| C2 | 0 | 0 | 0 | 0 | 67 |

`UdpInErrors` включает `UdpRcvbufErrors`: складывать их как две независимые
категории потерь нельзя. Kernel UDP receive queue error path увеличивает оба
счётчика при receive-buffer rejection; см.
[Linux UDP receive implementation](https://github.com/torvalds/linux/blob/master/net/ipv4/udp.c).
Наблюдаемое равенство с drops конкретного socket и application missing локализует
потери в receive socket queue. Финальная rx_queue0 исключает недочитанный к концу
drain backlog как объяснение этих missing.

Processed per-CPU и все исходные softnet columns сохранены. Интерпретируются
только первые3fields; time_squeeze — контекст исчерпания сетевого processing
budget, не число потерянных datagrams. Он растёт и при missing0 (напримерS2–S4/C2),
а вC1потери велики при меньшем time_squeeze. Поэтому связывать эти потери с
softnet budget только по корреляции нельзя; softnet dropped во всех runs0.
[Формат export в kernel](https://github.com/torvalds/linux/blob/master/net/core/net-procfs.c).

## Что показали два эксперимента

**Buffer size.** При100K/s переход64→256KiB устранил наблюдаемые потери в этой
серии:1258→0/500000. Дальнейшее увеличение не дало дополнительной observed delivery
benefit. p99 не растёт строго монотонно, диапазоны пересекаются; объявлять большой
buffer всегда более медленным оснований нет.

Unpaced256KiB потерял679messages,4MiB —0; median p99 вырос0,080→0,361ms.
Это наблюдаемый пример сочетания большей loss tolerance и большей tail latency.
Но losses произошли лишь в одном из5runsS5, p99 ranges пересекаются, actual
unpaced send rates различаются. Размер буфера не является доказанной единственной
причиной изменения p99. Малый buffer также исключает dropped messages из latency
распределения: меньшая measured latency не означает меньшую задержку всех попыток.

**Placement.** При фиксированных actual256KiB и target100K/s перенос receiver
сvCPU2 наvCPU0 к sender привёл к48,9688%aggregate missing и median p99 10,849ms
против0missing и0,225ms на разныхvCPU. Диапазоны p99 этой пары не пересекаются.
Actual sender rate остался около100K/s, но receive rate упал примерно вдвое.
Time sharing двух busy workers на одном vCPU создаёт периоды, когда receiver
не читает socket; наблюдаемый overflow объясняет missing. Scheduling trace для
точного разложения каждой задержки не снимался. Большой buffer не заменяет
достаточное CPU time для receiver.

Новая схема per-thread affinity отличается от LLT-013whole-JVM mask0,2.
Поэтому отсутствие missing при1MiBсейчас не опровергает прежние missing при1MiB:
изменились scheduling conditions. Historical runs не имеют ретроспективных
kernel counters; переносить точное объяснение на каждый из них без данных нельзя.

## Проверки и артефакты

- Windows `clean build`:319tests, failures/errors/skips0.
- Linux `testSchedulerLab`:25tests, включая7UDP и9TCP, failures/errors/skips0.
- Python parsing:4tests PASS; lengths/zero counters, uint32 wrap, CPU hotplug,
  socket identity/queue/drop parsing, malformed input. Java tests дополнительно
  проверяют configured buffer и observer lifecycle/failure без оставшихся workers.
- [Verification](validation/verification.txt):40exit0, per-run counter equalities,
  actual buffers,120stages affinity, timing order, sysctl equality и5source/test/
  runner SHA-256. Java/mpstat processes после suite отсутствуют.
- [CSV всех40JVM](run-001/results.csv), [summary](run-001/summary.json),
  [environment/hashes](run-001/metadata.json), [JUnit log](validation/tests.log).
  Каждый raw run содержит before/after nstat, softnet, `/proc/net/udp`, ss,
  kernel deltas, mpstat, timing, TID affinity, command/stdout/stderr/exit.
- [Reproduction/measurement contract](README.md),
  [plot script](plot.py), [SVG](results.svg). Plot показывает p99 каждой JVM
  отдельно и median; samples разных JVM не объединяются.

Benchmark/profiling сверх этого задания не выполнялся; следующий этап отдельно.
