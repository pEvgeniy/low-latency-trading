# LLT-016.2 — Aeron UDP reliable: локальные результаты

Дата: 8 ноября 2026. Windows 11 x64 build 26200, Intel Family 6 Model 183,
20 logical CPUs; Corretto 21.0.4, Aeron 1.50.4 / Agrona 2.4.0, JNA 5.17.0.
JVM flags: --add-opens для Agrona; остальные GC/heap/JIT defaults.
Publisher закреплён за logical CPU 0, subscriber — CPU 2; physical topology
не установлена. Один SHARED driver и conductor unpinned.

U1/U2 выполнены без искусственных потерь, только offer(), UDP reliable=true
через IPv4 loopback, term 64 KiB, default MTU/socket settings. Два unpaced
warmup по 200000 сообщений, новые driver/workers перед measurement.
Пять fresh JVM на scenario, всего 10 JVM последовательно.

Все 27,500,000 измеренных сообщений доставлены: received=fragments=count,
missing=0, strict sequence/full-field validation PASS. Max payload 1376 bytes,
каждый callback unfragmented. CLOSED/MAX_POSITION_EXCEEDED/ERRORS/INVALID_PACKETS=0.

Таблица: median [min; max] по пяти JVM. Percentiles рассчитаны внутри каждой
JVM; median max — median пяти максимумов, не общий максимум.

| Metric | U1: 100K msg/s | U2: unpaced |
|---|---:|---:|
| Throughput msg/s | 99999.812 [99986.516; 100000.476] | 1647296.329 [1554691.997; 1723307.535] |
| Duration s | 5.000 [5.000; 5.001] | 3.035 [2.901; 3.216] |
| p50 µs | 17.300 [16.300; 17.800] | 164.300 [163.000; 166.600] |
| p99 µs | 9773.800 [1504.900; 11577.500] | 397.500 [393.200; 412.700] |
| p99.9 µs | 15212.700 [14150.200; 15468.500] | 1233.800 [1073.100; 1663.700] |
| max µs | 16198.900 [15617.800; 30568.100] | 16640.100 [16086.900; 19924.800] |
| Publisher CPU % | 97.187 [95.937; 98.437] | 98.563 [96.945; 98.848] |
| Subscriber CPU % | 98.749 [96.534; 99.959] | 98.976 [96.745; 99.627] |
| Publisher heap allocation B/s | 0.000 [0.000; 11.200] | 0.000 [0.000; 0.000] |
| Subscriber heap allocation B/s | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |
| BACK_PRESSURED attempts | 3426207.000 [1246594.000; 5606401.000] | 42604616.000 [35780998.000; 46135799.000] |
| ADMIN_ACTION attempts | 733.000 [733.000; 733.000] | 7331.000 [7331.000; 7331.000] |

Transport counters: суммы по пяти JVM каждого scenario (не pooled latency).

| Counter | U1 total | U2 total |
|---|---:|---:|
| nak_sent | 0 | 0 |
| nak_received | 0 | 0 |
| retransmits_sent | 0 | 0 |
| retransmitted_bytes | 0 | 0 |
| loss_gap_fills | 0 | 0 |
| loss_report_entries | 0 | 0 |
| loss_observations | 0 | 0 |
| loss_bytes | 0 | 0 |
| driver_errors | 0 | 0 |
| invalid_packets | 0 | 0 |

Driver before/after/delta, включая bytes/flow control/short sends/timeouts,
сохранены отдельно для каждой JVM в *.driver.csv. Worker CPU не включает
sender/receiver MediaDriver: для UDP эти threads выполняют transport work.
Коды offer отражают попытки, не lost messages; ADMIN_ACTION связан со
служебными переходами publication. Backpressure ожидание входит в latency.

Application-gap integration test PASS: publisher пропустил business sequence 50,
доставлено 99 сообщений, validator зафиксировал expected=50/observed=51 и missing=1.
NAK/retransmits/loss-report/errors=0. Strict validator отдельно проверен на
fail-fast и отсутствие мутации при gap. Это application gap поверх непрерывного
transport log; Aeron не может восстановить сообщение, которое не публиковалось.

Transport loss injection и reliable=false сравнение **не выполнены**:
готового isolated Linux/veth/netns environment нет. Docker engine недоступен,
сложный стенд не создавался. [Проверка среды](environment-probe.md).
Эти baseline runs не доказывают recovery под заданной вероятностью потерь
и не дают причинного сравнения recovery tails. Control packet loss не исследована.

Ограничения: desktop scheduling и непинненные driver/conductor, короткие warmup,
coarse Windows CPU counters, latency без scheduled-arrival lateness. Heap
allocation относится к workers, исключает driver и direct/mapped memory.
Причины tail latency без loss evidence не следует приписывать retransmission.
Данные IPC из LLT-016.1 не образуют одновременный контролируемый A/B с этим UDP run.

Raw: [results.csv](run-001/results.csv), [environment](run-001/environment.json),
[verification](run-001/verification/test-summary.json).
[Контракт и воспроизведение](README.md).
