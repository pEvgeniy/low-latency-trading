# LLT-014.2 — Blocking vs Selector vs Application Busy Polling

Расширение прежнего `UdpMarketDataLab`, Java 21, без новых dependencies.
Реализация, tests, runner и measurements — Codex по прямому запросу пользователя.
Старый receive()-based CLI и LLT-014.1 runner сохранены; новая серия использует
один connected DatagramChannel.read() path с тремя режимами ожидания.

Завершены30baseline JVM и3отдельные pidstat/perf JVM, missing0 во всех runs.
Linux latest schedulerLab27tests и2Python tests PASS; Windows clean build321tests PASS.
[Таблицы, графики, raw и известные ограничения](analysis.md).

## Фиксированные условия и гипотеза

| Mode | Channel mode | Ожидание |
|---|---|---|
| BLOCKING | blocking | DatagramChannel.read() блокируется до datagram |
| SELECTOR | nonblocking | read до0, затем Selector.select(), снова drain reads |
| SPIN | nonblocking | read loop, read0 увеличивает empty_reads, Thread.onSpinWait() |

IPv4 loopback, прежние24bytes binary protocol, sequence/validation/metrics,
System.nanoTime одной JVM. Sender vCPU0, receiver vCPU2, Java SO_RCVBUF256KiB,
SO_SNDBUF1MiB. Wrapper/JVM housekeeping наследуют mask1,3. Native TID affinity
устанавливается и проверяется до каждой W1/W2/M, как в LLT-014.1.

6конфигураций:3modes ×10K/100K msg/s, по5отдельных JVM,100000measurement messages.
В каждой JVM2warmup по20000 при той же частоте/mode/buffer/placement; warmup
drain100ms, measurement drain300ms. Порядок циклически меняется. Flags прежние:
-Xms256m -Xmx256m. Sysctl до/после сохраняются, изменения не требуются.

Гипотеза до measurements: blocking/selector могут уменьшить receiver CPU на
низкой частоте, spin может снизить ожидание ценой постоянной загрузки vCPU.
Отдельно проверить p99/p99.9, missing и kernel drops: одна p50 не определяет
выбор режима. Если p99 не улучшается или возникают потери, одной меньшей p50
недостаточно для инженерного вывода. VM vCPU affinity не гарантирует выделенный
host physical core.

## Общий receive path

Все три режима читают через connected read(), без возвращаемого SocketAddress.
Используются прежние direct buffers: tx24/rx25. Rx25 позволяет отвергать
oversized datagrams. Положительный read означает одну datagram, частичная
сборка потока здесь не требуется. Валидные сообщения передаются primitives
в прежний MetricsCollector; новых message objects нет. Это не измерение zero-GC.
Nonblocking read0 не позволяет отличить отсутствие данных от zero-length UDP
datagram; генератор посылает только24bytes. Zero-length traffic в suite отсутствует.

SELECTOR имеет один OP_READ key. После read0 вызывается select(), число его
вызовов и возвращённых ready keys учитывается отдельно; selectedKeys.clear()
позволяет следующему select обновить readiness. Один readiness event не равен
одной datagram: после пробуждения receiver читает до read0. Последний wakeup
при завершении может дать select result0 и включается в select_calls.
SPIN empty_reads включает idle/drain, остальные modes имеют empty_reads0.

Sender timestamp — непосредственно перед encode/send соответствующей datagram.
Receiver timestamp — сразу после возврата read(), до flip/validation/decode.
Одинаковые endpoints для всех3modes. Pacing fixed-schedule догоняет опоздавшие
слоты; latency не включает опоздание к scheduled slot. Percentiles exact
nearest-rank только delivered unique, без coordinated-omission correction.

## Bounded drain, snapshot и завершение

1. Main ждёт sender, затем прежний интервал drain от volatile doneAt.
2. После drain ставит volatile stopRequested. SPIN выходит из loop; SELECTOR
   получает wakeup(), выходит и паркуется на release latch. Native TID сохраняется.
   BLOCKING остаётся в read() до закрытия channel.
3. Main фиксирует receiver thread CPU через ThreadMXBean по живому Java thread ID
   и process CPU/wall. После этого сигнализирует wrapper DONE M. Эти clocks не
   включают external snapshots, output, sorting или последующее close/join.
4. Wrapper читает final `/proc/PID/task/TID/status`, nstat и drops живого socket.
   Затем ACK разрешает закрыть receiver. Close разблокирует BLOCKING read;
   ожидаемый ClosedChannelException при stopRequested — штатное завершение.
   Все workers release/interrupt/join до возврата. Новых sentinel packets нет.

Receiver context switches — разность voluntary_ctxt_switches и
nonvoluntary_ctxt_switches из task status непосредственно перед GO и после DONE,
когда TID ещё существует. Это boundary snapshots, без1s sampling error. Они
включают небольшой contribution парковки при завершении SPIN/SELECTOR; закрытие
BLOCKING channel идёт после snapshot. Raw task status и timestamps сохранены.
Receiver CPU % = receiver_cpu_ns / wall_ns ×100,100%=одинlogical CPU.
Process CPU % — сумма всей JVM / тот же wall, включает generator и drain.

`run.py` повторно использует kernel snapshot/affinity helpers LLT-014.1 без
изменения старого runner. До/после каждого measurement — nstat absolute counters,
raw softnet, `/proc/net/udp` и ss по receiver port/inode. Они сохраняются отдельно
от warmup. Main series не запускает pidstat/perf. Protocol timeout wrapper и
hard deadline/joins в Java не дают ждать последнего потерянного номера бесконечно.

Thread ownership прежний: buffers/metrics у одного worker; start/launch/ready/
quiesce/release/join задают publication, volatile stop/done и AtomicReference —
управление завершением/failure. Before-close hook выполняется main thread вне
трафика после drain; errors cleanup закрывает channels и завершает workers.
State O(N) для samples/seen, O(1) decode и counters, sorting O(N log N) после окна.

## Отдельная диагностика и воспроизведение

```sh
./gradlew :trading-orderbook:testSchedulerLab --console=plain
python3 -B -m unittest discover -s docs/experiments/udp-wait -p test_modes.py -v
./gradlew --stop
python3 -B docs/experiments/udp-wait/run.py docs/experiments/udp-wait/NEW-RUN
# Отдельные3JVM при100K/s, без включения в baseline:
python3 -B docs/experiments/udp-wait/run.py docs/experiments/udp-wait/NEW-DIAGNOSTIC \
  --rounds 1 --rates 100000 --diagnostics --sudo-perf
```

Последняя команда читает sudo credential из stdin; credential не сохраняется
в args, metadata или файлах. Для интерактивного запуска безопасно прочитать
credential через getpass в supervisor и передать через stdin pipe. Без
--sudo-perf доступны pidstat и boundary counters без root.

Diagnostic JVMs имеют тот же workload/placement, но дополнительно pidstat
`-t -u -w -p PID 1` и sudo perf stat `-e context-switches,cpu-migrations,task-clock
-t receiverTID -- sleep 3`. Attach после warmup, перед GO, завершение ограничено
sleep3. Perf window шире packet window и включает boundary/teardown; pidstat1s
может перекрывать границы. Поэтому diagnostic latency не используется как
baseline, а perf/pidstat counts не обязаны точно совпадать с task-status deltas.
Начало/конец monitor и GO/DONE отмечены в timing.json. Sysctl не меняются.

Источники:
- [Java21 DatagramChannel: connected read и закрытие](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/DatagramChannel.html)
- [Java21 Selector: readiness, selected keys и wakeup](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/Selector.html)
- [Linux perf security](https://docs.kernel.org/admin-guide/perf-security.html)
