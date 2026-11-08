# LLT-016.2 — Aeron UDP Reliability & Recovery

Реализация Codex по прямому запросу. `AeronUdpLab` использует workers, codec,
buffers, pacing, latency boundaries и shutdown LLT-016.1. Поддерживается только
`offer()`. Domain и production dependency graph не меняются, новых dependencies нет.

## Транспорт и сценарии

| Scenario | Subscription | Rate | Messages/JVM | Fresh JVMs |
|---|---|---:|---:|---:|
| U1 | Aeron UDP reliable | 100000 msg/s | 500000 | 5 |
| U2 | Aeron UDP reliable | unpaced | 5000000 | 5 |

Один embedded MediaDriver в SHARED mode обслуживает UDP sender/receiver на IPv4
loopback. Subscription регистрируется с `aeron:udp?endpoint=127.0.0.1:0|reliable=true`;
после bounded ожидания `resolvedEndpoint()` publication использует выбранный
OS порт. Это реальные UDP sockets; тесты проверяют положительные BYTES_SENT и
BYTES_RECEIVED. Publication term length 64 KiB, как у IPC lab, остальные настройки
MTU/socket buffers/flow control стандартные. Это локальный single-driver transport,
не два хоста и не latency физической сети.

40-byte BIG_ENDIAN format и детерминированные значения восьми полей сохранены.
Один direct buffer на publisher, без per-message DTO. Sequence/timestamp/payload
не меняются при отрицательном результате offer. Успех продвигает sequence, все
пять negative codes считаются отдельно. CLOSED/MAX_POSITION_EXCEEDED терминальны.
Сначала проверяются поля сообщения, затем business sequence. В U1/U2 любой gap,
duplicate, out-of-order или invalid field завершает run ошибкой. Полный tail
обязателен: sent==received==fragments==count. Max payload и UNFRAGMENTED flags
проверяются; `poll()` продолжает считать fragments, а не логические сообщения.

Два unpaced warmup по 200000 сообщений в каждой JVM, затем новые driver/workers
для measurement. Порядок U1/U2 чередуется между forks. Publisher logical CPU0,
subscriber CPU2; SetThreadAffinityMask проверяется до измерения. Driver/conductor
не закреплены, их CPU не включён в worker CPU metrics. Single Windows CPU group,
physical P/E/SMT topology не установлена. Warmup не гарантирует steady state.

## Что измеряется

Latency: `nanoTime()` перед первой encode/offer → первая инструкция FragmentHandler
для полного сообщения. Sample сохраняется после успешной validation. Retry/backpressure
входит, ожидание scheduled timestamp не входит; опоздавший publisher может делать
catch-up bursts. Это publication-to-handler latency, без coordinated-omission
correction. Quantiles nearest-rank по всем полученным сообщениям. Throughput:
count/(lastReceive-firstPublishTimestamp). CPU каждого worker — ThreadMXBean ns
и % его собственного traffic wall interval. Heap allocation B/s — worker deltas
на общий E2E interval; без direct/mapped memory и служебных threads Aeron.

Перед traffic gate main снимает driver counters, после join и полного drain —
повторно, до закрытия publication/subscription. В отдельном `*.driver.csv`
сохраняются before/after/delta для ошибок, UDP bytes, NAK, retransmits,
retransmitted bytes, gap fills, short sends, flow-control и timeout counters.
ERRORS в основном CSV — cumulative after, остальные transport columns — delta.
Снимки разных счётчиков не атомарны друг относительно друга; driver ещё работает,
поэтому control traffic может изменяться около границы snapshot. Это не packet capture.

LossReportReader читает report нового driver до закрытия: entries, observation
count, total bytes lost. Recovery counters и loss report относятся к транспорту;
они отдельно от application missing и negative offer results. Нулевой error counter
сам по себе не доказывает отсутствие транспортных потерь: для этого отдельно
показываются NAK/retransmission/loss observations. Непроизвольные потери/reordering
обычного UDP baseline возможны и не считаются управляемой injection.

Counters read/report mapping, sorting и CSV выполняются вне worker measurement.
Driver startup/close, buffers и result array также вне него. Общий deadline
ограничивает startup/traffic/drain, внутренние registration timeouts Aeron остаются
bounded своими default settings. При ошибке AtomicReference сообщает peer;
finally interrupts и join завершает workers. Counters thread-confined; main
читает их после join, startup/traffic gates — CountDownLatch. Hot path O(1),
latency array O(count), sort после measurement O(count log count).

## Application gap

Детерминированный integration test публикует sequences 1..100, **не вызывая offer
для business sequence 50**. Темп 1000 msg/s и маленький объём уменьшают риск
посторонних UDP socket losses. Ожидание: sent=received=fragments=99,
applicationMissing=1, gapEvents=1, firstExpected=50, firstObserved=51.
NAK/retransmits/gap fills/driver errors/invalid packets/loss report должны быть 0.
В transport log нет дырки: Aeron последовательно передаёт все записанные сообщения,
но не знает смысла business sequence внутри payload.

В этом тесте validator работает в diagnostic mode: фиксирует gap и проверяет
оставшийся tail. Это наблюдение, без восстановления книги или обещания продолжать
business processing после gap. Обычные U1/U2 используют strict mode; отдельный unit
test проверяет fail-fast на gap и отсутствие частичной мутации validator state.
Другой unit test проверяет invalid payload, duplicate/out-of-order и отсутствие
изменения gap counters при invalid field.

## Transport loss injection: не выполнено

Read-only проверка среды: WSL зарегистрировал только `docker-desktop`; Docker
Linux engine недоступен (named pipe `dockerDesktopLinuxEngine` отсутствует).
Готового изолированного Linux окружения с veth/network namespaces нет. В соответствии
с заданием новый виртуальный сетевой стенд не создавался, рабочие интерфейсы не
менялись. `reliable=false` под контролируемой transport loss не запускался.
[Запись проверки среды](environment-probe.md).

Application gap не заменяет transport-loss experiment. Здесь нет подтверждённой
injection, измеренных injected packet drops или сравнения recovery tails reliable/
unreliable. Даже если baseline покажет NAK/retransmits, этого недостаточно для
вывода о причинном влиянии управляемых потерь.

Если позже появится готовый isolated Linux lab, нужно фиксировать veth/netns topology,
matching rules и drop counters до/после, отдельно учитывать DATA и control traffic
(NAK/SM/SETUP), сохранять packet evidence и Aeron loss reports, сравнивать одинаковые
reliable/unreliable workloads и latency относительно baseline. Одна лишь настройка
процента netem без подтверждения фактических drops не будет доказательством.

## Воспроизведение

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat clean build :trading-orderbook:prepareAeronLab
powershell -NoProfile -ExecutionPolicy Bypass -File docs/experiments/aeron-udp/run.ps1 -OutputDir docs/experiments/aeron-udp/run-local-new
python docs/experiments/aeron-udp/summarize.py docs/experiments/aeron-udp/run-local-new
```

Output directory должна быть новой. Raw сохраняет CSV каждой JVM, driver counters,
stderr/commands, metadata, git diff/status, SHA256 и точные source snapshots.
[Фактические результаты](analysis.md). Исторические IPC результаты не перезаписываются.

## Первоисточники

- [Delivery assurances, reliable/unreliable и NAK recovery](https://github.com/aeron-io/aeron/wiki/Message-Delivery-Assurances)
- [Aeron transport protocol](https://github.com/aeron-io/aeron/wiki/Transport-Protocol-Specification)
- [LossStat и подтверждение transport loss](https://aeron.io/docs/cookbook-content/aeron-loss-stat/)
