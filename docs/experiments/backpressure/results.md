# LLT-009.1 — локальные результаты

Сгенерировано `analyze.py` из 32 CSV. 5 warmup + 10 measurement trials на JVM;
warmup исключены из таблиц. Throughput/CPU — медианы trials из THROUGHPUT pass;
FULL/PENDING/rejected — суммы 10 trials этого pass. Latency — медианы
соответствующих per-trial percentiles из отдельного LATENCY pass; единицы мкс.
Это не pooled percentiles и не confidence intervals. CPU — сумма CPU time всех producers
и отдельно CPU consumer; значения в мс на trial. Occupancy — максимум наблюдений
диагностического pass, включая reservations, не число готовых payloads.

## CLOSED, 1P + 1C, capacity 1024

| Policy | Throughput msg/s median [min–max] | FULL total | Rejected total | PENDING total | Producer CPU ms | Consumer CPU ms | Max occupancy observed |
|---|---:|---:|---:|---:|---:|---:|---:|
| SPIN | 269,090 [166,028–269,752] | 111,780,979 | 0 | 3 | 234.375 | 250.000 | 1024 |
| YIELD | 268,048 [168,481–270,921] | 31,509,246 | 0 | 2 | 234.375 | 250.000 | 1024 |
| PARK | 67,173 [66,974–67,455] | 630 | 0 | 388 | 0.000 | 937.500 | 1024 |
| REJECT | 268,911 [262,243–270,082] | 644,841 | 644,841 | 0 | 0.000 | 0.000 | 1024 |

| Policy | Successful send p50 / p99 / p99.9 µs | E2E p50 / p99 / p99.9 µs | Rejection p50 / p99 / p99.9 µs | Accepted latency samples total |
|---|---:|---:|---:|---:|
| SPIN | 3.700 / 5.400 / 25.450 | 3842.150 / 4317.400 / 4388.550 | n/a / n/a / n/a | 655,360 |
| YIELD | 3.700 / 5.800 / 28.050 | 3827.550 / 4367.600 / 4395.650 | n/a / n/a / n/a | 655,360 |
| PARK | 0.000 / 0.100 / 41.050 | 3175.650 / 6439.950 / 6890.900 | n/a / n/a / n/a | 655,360 |
| REJECT | 0.000 / 0.100 / 2.350 | 3434.450 / 4153.550 / 4165.500 | 0.000 / 0.100 / 0.100 | 17,191 |

## CLOSED, 4P + 1C, capacity 1024

| Policy | Throughput msg/s median [min–max] | FULL total | Rejected total | PENDING total | Producer CPU ms | Consumer CPU ms | Max occupancy observed |
|---|---:|---:|---:|---:|---:|---:|---:|
| SPIN | 268,596 [168,560–271,485] | 398,968,333 | 0 | 0 | 906.250 | 250.000 | 1024 |
| YIELD | 270,187 [170,520–273,271] | 114,862,096 | 0 | 0 | 945.312 | 250.000 | 1024 |
| PARK | 67,495 [66,987–67,827] | 2,369 | 0 | 595 | 0.000 | 953.125 | 1024 |
| REJECT | 253,740 [205,848–267,904] | 638,019 | 638,019 | 1 | 0.000 | 0.000 | 1024 |

| Policy | Successful send p50 / p99 / p99.9 µs | E2E p50 / p99 / p99.9 µs | Rejection p50 / p99 / p99.9 µs | Accepted latency samples total |
|---|---:|---:|---:|---:|
| SPIN | 7.350 / 95.950 / 336.800 | 3826.100 / 4451.450 / 4528.900 | n/a / n/a / n/a | 655,360 |
| YIELD | 10.950 / 71.700 / 138.000 | 3820.900 / 4220.100 / 4264.200 | n/a / n/a / n/a | 655,360 |
| PARK | 0.150 / 1.600 / 15529.800 | 3170.900 / 6470.000 / 16503.050 | n/a / n/a / n/a | 655,360 |
| REJECT | 0.100 / 0.400 / 1.000 | 2521.800 / 4177.650 / 4188.000 | 0.000 / 0.100 / 0.200 | 12,004 |

## SCHEDULED, 1P + 1C, capacity 1024

| Policy | Throughput msg/s median [min–max] | FULL total | Rejected total | PENDING total | Producer CPU ms | Consumer CPU ms | Max occupancy observed |
|---|---:|---:|---:|---:|---:|---:|---:|
| SPIN | 268,709 [160,065–270,621] | 113,219,617 | 0 | 5 | 250.000 | 250.000 | 1024 |
| YIELD | 268,443 [168,818–271,832] | 31,675,906 | 0 | 0 | 242.188 | 250.000 | 1024 |
| PARK | 67,486 [67,139–67,752] | 630 | 0 | 2,488 | 0.000 | 929.688 | 1024 |
| REJECT | 268,015 [266,020–271,180] | 469,556 | 469,556 | 1 | 62.500 | 62.500 | 1024 |

| Policy | Successful send p50 / p99 / p99.9 µs | E2E p50 / p99 / p99.9 µs | Rejection p50 / p99 / p99.9 µs | Accepted latency samples total |
|---|---:|---:|---:|---:|
| SPIN | 3.600 / 5.400 / 23.750 | 3835.950 / 4284.400 / 4311.350 | n/a / n/a / n/a | 655,360 |
| YIELD | 3.600 / 5.400 / 22.950 | 3821.100 / 4504.200 / 4601.000 | n/a / n/a / n/a | 655,360 |
| PARK | 0.000 / 0.100 / 30.850 | 3142.750 / 6408.850 / 6810.150 | n/a / n/a / n/a | 655,360 |
| REJECT | 0.050 / 0.100 / 0.100 | 3821.200 / 4042.450 / 4064.050 | 0.000 / 0.100 / 0.100 | 184,127 |

Target: **1,000,000 generated messages/s aggregate**, fixed absolute schedule.

| Policy / pass | Actual generation msg/s | Lag p50 / p99 / p99.9 µs | Max lag ms | Events late by > one producer period |
|---|---:|---:|---:|---:|
| SPIN / THROUGHPUT | 272,904 | 85615.550 / 172780.300 / 174432.500 | 337.692 | 642,848 / 655,360 |
| SPIN / LATENCY | 269,997 | 86649.950 / 175420.500 / 177019.000 | 341.943 | 642,380 / 655,360 |
| YIELD / THROUGHPUT | 272,759 | 85675.800 / 172962.150 / 174563.600 | 316.533 | 642,995 / 655,360 |
| YIELD / LATENCY | 270,360 | 87150.200 / 175104.000 / 176693.550 | 318.973 | 642,533 / 655,360 |
| PARK / THROUGHPUT | 67,637 | 439528.600 / 888456.850 / 903676.650 | 909.002 | 643,957 / 655,360 |
| PARK / LATENCY | 68,266 | 446560.700 / 893554.300 / 895208.800 | 901.749 | 645,006 / 655,360 |
| REJECT / THROUGHPUT | 1,000,015 | 0.000 / 2.300 / 34.400 | 0.116 | 8,013 / 655,360 |
| REJECT / LATENCY | 1,000,015 | 0.000 / 5.350 / 65.050 | 0.115 | 10,676 / 655,360 |

## SCHEDULED, 4P + 1C, capacity 1024

| Policy | Throughput msg/s median [min–max] | FULL total | Rejected total | PENDING total | Producer CPU ms | Consumer CPU ms | Max occupancy observed |
|---|---:|---:|---:|---:|---:|---:|---:|
| SPIN | 266,005 [168,399–272,802] | 437,955,635 | 0 | 0 | 890.625 | 250.000 | 1024 |
| YIELD | 267,698 [170,611–271,501] | 113,490,300 | 0 | 0 | 921.875 | 250.000 | 1024 |
| PARK | 67,619 [67,319–68,617] | 2,301 | 0 | 678 | 0.000 | 921.875 | 1024 |
| REJECT | 270,038 [267,492–271,170] | 468,608 | 468,608 | 0 | 250.000 | 62.500 | 1024 |

| Policy | Successful send p50 / p99 / p99.9 µs | E2E p50 / p99 / p99.9 µs | Rejection p50 / p99 / p99.9 µs | Accepted latency samples total |
|---|---:|---:|---:|---:|
| SPIN | 7.200 / 106.050 / 400.150 | 3805.050 / 4343.350 / 4464.400 | n/a / n/a / n/a | 655,360 |
| YIELD | 10.900 / 75.350 / 152.250 | 3823.900 / 5208.200 / 5253.650 | n/a / n/a / n/a | 655,360 |
| PARK | 0.100 / 0.900 / 15609.350 | 3148.300 / 6371.300 / 16347.900 | n/a / n/a / n/a | 655,360 |
| REJECT | 0.100 / 0.100 / 0.200 | 3809.850 / 3980.550 / 4016.700 | 0.000 / 0.100 / 0.100 | 184,433 |

Target: **1,000,000 generated messages/s aggregate**, fixed absolute schedule.

| Policy / pass | Actual generation msg/s | Lag p50 / p99 / p99.9 µs | Max lag ms | Events late by > one producer period |
|---|---:|---:|---:|---:|
| SPIN / THROUGHPUT | 270,105 | 85662.100 / 176815.400 / 177493.500 | 317.619 | 643,292 / 655,360 |
| SPIN / LATENCY | 271,925 | 92762.600 / 175502.900 / 175794.400 | 318.619 | 644,295 / 655,360 |
| YIELD / THROUGHPUT | 271,833 | 86335.400 / 175650.650 / 175885.350 | 312.624 | 643,043 / 655,360 |
| YIELD / LATENCY | 269,308 | 88135.950 / 176667.450 / 177844.300 | 316.250 | 643,189 / 655,360 |
| PARK / THROUGHPUT | 67,763 | 441402.750 / 889265.300 / 902534.250 | 907.253 | 647,473 / 655,360 |
| PARK / LATENCY | 67,252 | 444598.150 / 897814.300 / 908912.500 | 913.278 | 646,730 / 655,360 |
| REJECT / THROUGHPUT | 1,000,015 | 0.000 / 1.600 / 55.600 | 0.146 | 5,356 / 655,360 |
| REJECT / LATENCY | 1,000,015 | 0.000 / 1.500 / 58.500 | 0.189 | 5,476 / 655,360 |

## Correctness

Во всех 480 trials (160 warmup + 320 measurement):
accepted == consumed, lost accepted = 0, duplicates = 0, ordering violations = 0;
rejected IDs не извлекались. Retry policies не отвергли ни одного сообщения.
Отдельный deterministic REJECT test: accepted 1024, rejected 1024, drained 1024.
