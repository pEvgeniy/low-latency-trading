# Results — run-001

Throughput: **million events/s**, mean ± JMH 99.9% error. One event is one step of a full traversal.

| N | Store | Sequential | Random | Update | Full event |
|---:|---|---:|---:|---:|---:|
| 1,024 | object | 3127.91 ± 2215.92 | 2769.42 ± 1362.04 | 1570.69 ± 1058.52 | 1570.09 ± 1000.03 |
| 1,024 | primitive | 4566.16 ± 1002.71 | 4110.07 ± 1316.79 | 2140.03 ± 552.38 | 6615.83 ± 3601.40 |
| 1,024 | heapPacked | 4363.19 ± 1153.49 | 2246.89 ± 1049.31 | 1846.63 ± 843.58 | 2021.46 ± 947.83 |
| 1,024 | direct | 4369.70 ± 1142.46 | 2261.64 ± 1039.36 | 1817.00 ± 806.49 | 2384.13 ± 941.32 |
| 65,536 | object | 1852.42 ± 464.62 | 740.14 ± 283.51 | 813.49 ± 100.67 | 1366.12 ± 500.91 |
| 65,536 | primitive | 4299.27 ± 773.83 | 2318.66 ± 1310.94 | 1860.56 ± 411.29 | 3176.81 ± 1419.77 |
| 65,536 | heapPacked | 3493.00 ± 822.82 | 927.78 ± 254.98 | 1405.61 ± 436.18 | 1715.01 ± 700.87 |
| 65,536 | direct | 2602.88 ± 869.98 | 1122.25 ± 351.09 | 1484.55 ± 470.97 | 1943.54 ± 579.91 |
| 1,048,576 | object | 375.76 ± 247.45 | 116.61 ± 9.78 | 332.70 ± 170.41 | 383.47 ± 241.41 |
| 1,048,576 | primitive | 3938.05 ± 980.38 | 496.22 ± 246.07 | 944.49 ± 730.33 | 1062.29 ± 827.79 |
| 1,048,576 | heapPacked | 629.84 ± 315.14 | 154.04 ± 13.41 | 434.77 ± 217.29 | 520.52 ± 299.13 |
| 1,048,576 | direct | 686.32 ± 334.51 | 153.85 ± 10.18 | 440.43 ± 226.63 | 530.37 ± 300.61 |

## Allocations

Raw GC-profiler B/op means bytes per **full scan**; B/event divides this by N. Residual harness/JVM allocations are retained.

| Workload | N | Store | B/scan | B/event |
|---|---:|---|---:|---:|
| sequentialScan | 1,024 | object | 0.00555107 | 5.42097e-06 |
| randomAccess | 1,024 | object | 0.00555209 | 5.42197e-06 |
| updateWorkload | 1,024 | object | 0.0107782 | 1.05256e-05 |
| fullEventScan | 1,024 | object | 0.0105353 | 1.02884e-05 |
| sequentialScan | 1,024 | primitive | 0.00308449 | 3.01219e-06 |
| randomAccess | 1,024 | primitive | 0.00351711 | 3.43468e-06 |
| updateWorkload | 1,024 | primitive | 0.00662167 | 6.46648e-06 |
| fullEventScan | 1,024 | primitive | 0.00239809 | 2.34189e-06 |
| sequentialScan | 1,024 | heapPacked | 0.00325218 | 3.17595e-06 |
| randomAccess | 1,024 | heapPacked | 0.00675501 | 6.59668e-06 |
| updateWorkload | 1,024 | heapPacked | 0.00804435 | 7.85581e-06 |
| fullEventScan | 1,024 | heapPacked | 0.00756146 | 7.38424e-06 |
| sequentialScan | 1,024 | direct | 0.0032494 | 3.17324e-06 |
| randomAccess | 1,024 | direct | 0.00670037 | 6.54333e-06 |
| updateWorkload | 1,024 | direct | 0.00825548 | 8.06199e-06 |
| fullEventScan | 1,024 | direct | 0.00617611 | 6.03136e-06 |
| sequentialScan | 65,536 | object | 0.493904 | 7.53638e-06 |
| randomAccess | 65,536 | object | 1.26309 | 1.92732e-05 |
| updateWorkload | 65,536 | object | 1.08892 | 1.66157e-05 |
| fullEventScan | 65,536 | object | 0.684491 | 1.04445e-05 |
| sequentialScan | 65,536 | primitive | 0.208552 | 3.18225e-06 |
| randomAccess | 65,536 | primitive | 0.438605 | 6.69259e-06 |
| updateWorkload | 65,536 | primitive | 0.486863 | 7.42894e-06 |
| fullEventScan | 65,536 | primitive | 0.30438 | 4.64447e-06 |
| sequentialScan | 65,536 | heapPacked | 0.26249 | 4.00527e-06 |
| randomAccess | 65,536 | heapPacked | 0.980055 | 1.49544e-05 |
| updateWorkload | 65,536 | heapPacked | 0.653133 | 9.96602e-06 |
| fullEventScan | 65,536 | heapPacked | 0.552567 | 8.4315e-06 |
| sequentialScan | 65,536 | direct | 0.358405 | 5.46882e-06 |
| randomAccess | 65,536 | direct | 0.818845 | 1.24946e-05 |
| updateWorkload | 65,536 | direct | 0.619502 | 9.45285e-06 |
| fullEventScan | 65,536 | direct | 0.47137 | 7.19254e-06 |
| sequentialScan | 1,048,576 | object | 45.1508 | 4.30591e-05 |
| randomAccess | 1,048,576 | object | 121.382 | 0.000115759 |
| updateWorkload | 1,048,576 | object | 47.4296 | 4.52324e-05 |
| fullEventScan | 1,048,576 | object | 43.5469 | 4.15296e-05 |
| sequentialScan | 1,048,576 | primitive | 3.69949 | 3.52811e-06 |
| randomAccess | 1,048,576 | primitive | 31.5034 | 3.0044e-05 |
| updateWorkload | 1,048,576 | primitive | 19.6291 | 1.87197e-05 |
| fullEventScan | 1,048,576 | primitive | 17.4243 | 1.66171e-05 |
| sequentialScan | 1,048,576 | heapPacked | 24.9439 | 2.37884e-05 |
| randomAccess | 1,048,576 | heapPacked | 92.2997 | 8.80239e-05 |
| updateWorkload | 1,048,576 | heapPacked | 35.9956 | 3.4328e-05 |
| fullEventScan | 1,048,576 | heapPacked | 31.0741 | 2.96346e-05 |
| sequentialScan | 1,048,576 | direct | 22.7958 | 2.17398e-05 |
| randomAccess | 1,048,576 | direct | 92.1005 | 8.78339e-05 |
| updateWorkload | 1,048,576 | direct | 35.9098 | 3.42462e-05 |
| fullEventScan | 1,048,576 | direct | 30.4446 | 2.90342e-05 |

## Estimated storage memory

Heap sizes exclude shared JVM state; direct excludes cleaner/deallocator metadata and allocator/page overhead. See methodology in parent README. Random indices add 4N+16 heap bytes.

| N | Store | Heap bytes (estimate) | Native payload bytes | Total MiB (estimate) |
|---:|---|---:|---:|---:|
| 1,024 | object | 45,088 | 0 | 0.0430 |
| 1,024 | primitive | 25,696 | 0 | 0.0245 |
| 1,024 | heapPacked | 32,864 | 0 | 0.0313 |
| 1,024 | direct | 88 | 32,768 | 0.0313 |
| 65,536 | object | 2,883,616 | 0 | 2.7500 |
| 65,536 | primitive | 1,638,496 | 0 | 1.5626 |
| 65,536 | heapPacked | 2,097,248 | 0 | 2.0001 |
| 65,536 | direct | 88 | 2,097,152 | 2.0001 |
| 1,048,576 | object | 46,137,376 | 0 | 44.0000 |
| 1,048,576 | primitive | 26,214,496 | 0 | 25.0001 |
| 1,048,576 | heapPacked | 33,554,528 | 0 | 32.0001 |
| 1,048,576 | direct | 88 | 33,554,432 | 32.0001 |

ThreadMXBean: all 60 trials (5 × 4 stores × 3 sizes) allocated 0 bytes for 1M put+all-field-read operations after warmup.
