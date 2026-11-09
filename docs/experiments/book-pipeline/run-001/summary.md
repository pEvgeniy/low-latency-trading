# LLT-018.1 — локальная сводка

Медианы показателей пяти JVM; диапазон p99 — min..max между JVM. Все времена в μs.
Это не pooled percentiles и не доверительные интервалы. Segment percentiles не складываются.

## Минимально инструментированный E2E

| Transport | Book | Rate | msg/s | p50 | p99 (range) | p99.9 | max (worst JVM) | B/event workers | CPU sender/receiver/book % |
|---|---|---:|---:|---:|---:|---:|---:|---:|---|
| IPC | SINGLE_THREAD | 0 | 5320479 | 5592.500 | 7631.501 (3141.700..12617.600) | 7701.401 | 12619.400 | 194.5 | 142.6/137.9/0.0 |
| IPC | SINGLE_THREAD | 100000 | 100003 | 0.400 | 804.900 (107.100..5744.200) | 9355.700 | 15505.900 | 194.5 | 96.9/96.9/0.0 |
| IPC | SPSC | 0 | 3111920 | 14890.299 | 20367.099 (10851.500..27917.800) | 20371.800 | 27945.500 | 218.5 | 101.1/97.5/97.2 |
| IPC | SPSC | 100000 | 100001 | 0.600 | 1700.800 (93.700..5509.500) | 7875.400 | 12039.300 | 218.5 | 93.7/96.9/100.0 |
| UDP | SINGLE_THREAD | 0 | 263160 | 187566.200 | 335158.100 (305255.000..342357.700) | 335266.300 | 346939.300 | 194.5 | 85.6/99.2/0.0 |
| UDP | SINGLE_THREAD | 100000 | 99837 | 488.400 | 5683.600 (3375.400..7706.800) | 8062.200 | 12530.900 | 194.5 | 96.9/98.3/0.0 |
| UDP | SPSC | 0 | 255981 | 190479.600 | 332715.200 (255310.100..359568.700) | 332727.400 | 362104.201 | 218.5 | 92.2/97.5/97.5 |
| UDP | SPSC | 100000 | 100001 | 536.400 | 3910.000 (3515.300..33420.500) | 7896.700 | 36031.600 | 218.5 | 95.3/95.2/98.4 |

## Diagnostic segments

| Transport | Book | Rate | Segment | p50 μs | p99 μs | p99.9 μs |
|---|---|---:|---|---:|---:|---:|
| IPC | SINGLE_THREAD | 0 | book | 0.100 | 0.300 | 1.300 |
| IPC | SINGLE_THREAD | 0 | decode_adapter | 0.000 | 0.100 | 0.300 |
| IPC | SINGLE_THREAD | 0 | e2e | 10265.900 | 17527.600 | 17971.200 |
| IPC | SINGLE_THREAD | 0 | receiver_dispatch | 0.000 | 0.200 | 0.200 |
| IPC | SINGLE_THREAD | 0 | scheduled_e2e | 10265.900 | 17527.600 | 17971.200 |
| IPC | SINGLE_THREAD | 0 | transport | 10265.500 | 17527.200 | 17970.900 |
| IPC | SINGLE_THREAD | 0 | validation | 0.000 | 0.100 | 0.100 |
| IPC | SINGLE_THREAD | 100000 | book | 0.100 | 0.500 | 1.500 |
| IPC | SINGLE_THREAD | 100000 | decode_adapter | 0.100 | 0.200 | 0.301 |
| IPC | SINGLE_THREAD | 100000 | e2e | 0.500 | 6130.700 | 14600.400 |
| IPC | SINGLE_THREAD | 100000 | receiver_dispatch | 0.100 | 0.200 | 0.200 |
| IPC | SINGLE_THREAD | 100000 | scheduled_e2e | 0.500 | 6130.700 | 14828.900 |
| IPC | SINGLE_THREAD | 100000 | transport | 0.200 | 6130.400 | 14600.200 |
| IPC | SINGLE_THREAD | 100000 | validation | 0.000 | 0.100 | 0.100 |
| IPC | SPSC | 0 | book | 0.100 | 0.700 | 2.600 |
| IPC | SPSC | 0 | decode_adapter | 0.000 | 0.300 | 1.200 |
| IPC | SPSC | 0 | e2e | 12907.500 | 23936.300 | 24001.400 |
| IPC | SPSC | 0 | handoff_wait | 0.200 | 0.900 | 3.000 |
| IPC | SPSC | 0 | queue_hop | 358.500 | 501.400 | 535.100 |
| IPC | SPSC | 0 | receiver_dispatch | 0.100 | 0.200 | 0.300 |
| IPC | SPSC | 0 | scheduled_e2e | 12907.500 | 23936.300 | 24001.400 |
| IPC | SPSC | 0 | transport | 12420.800 | 23436.800 | 23786.800 |
| IPC | SPSC | 0 | validation | 0.000 | 0.100 | 0.101 |
| IPC | SPSC | 100000 | book | 0.100 | 1.000 | 3.000 |
| IPC | SPSC | 100000 | decode_adapter | 0.100 | 0.400 | 2.800 |
| IPC | SPSC | 100000 | e2e | 0.700 | 819.700 | 4651.500 |
| IPC | SPSC | 100000 | handoff_wait | 0.100 | 0.200 | 1.300 |
| IPC | SPSC | 100000 | queue_hop | 0.200 | 56.000 | 1107.500 |
| IPC | SPSC | 100000 | receiver_dispatch | 0.100 | 0.200 | 0.300 |
| IPC | SPSC | 100000 | scheduled_e2e | 0.800 | 1777.100 | 5027.700 |
| IPC | SPSC | 100000 | transport | 0.200 | 311.700 | 3237.100 |
| IPC | SPSC | 100000 | validation | 0.000 | 0.100 | 0.100 |
| UDP | SINGLE_THREAD | 0 | book | 0.100 | 0.300 | 2.600 |
| UDP | SINGLE_THREAD | 0 | decode_adapter | 0.100 | 0.700 | 1.300 |
| UDP | SINGLE_THREAD | 0 | e2e | 192887.100 | 351387.700 | 351651.600 |
| UDP | SINGLE_THREAD | 0 | receiver_dispatch | 0.100 | 0.101 | 0.200 |
| UDP | SINGLE_THREAD | 0 | scheduled_e2e | 192887.100 | 351387.700 | 351651.600 |
| UDP | SINGLE_THREAD | 0 | transport | 192886.800 | 351387.300 | 351651.300 |
| UDP | SINGLE_THREAD | 0 | validation | 0.000 | 0.100 | 0.100 |
| UDP | SINGLE_THREAD | 100000 | book | 0.100 | 0.600 | 2.600 |
| UDP | SINGLE_THREAD | 100000 | decode_adapter | 0.100 | 0.900 | 1.600 |
| UDP | SINGLE_THREAD | 100000 | e2e | 625.100 | 9402.200 | 13463.300 |
| UDP | SINGLE_THREAD | 100000 | receiver_dispatch | 0.100 | 0.101 | 0.200 |
| UDP | SINGLE_THREAD | 100000 | scheduled_e2e | 631.201 | 9402.300 | 14369.801 |
| UDP | SINGLE_THREAD | 100000 | transport | 624.700 | 9401.800 | 13463.100 |
| UDP | SINGLE_THREAD | 100000 | validation | 0.000 | 0.100 | 0.100 |
| UDP | SPSC | 0 | book | 0.100 | 0.299 | 1.300 |
| UDP | SPSC | 0 | decode_adapter | 0.000 | 0.700 | 1.300 |
| UDP | SPSC | 0 | e2e | 175657.799 | 316328.000 | 317427.400 |
| UDP | SPSC | 0 | handoff_wait | 0.000 | 0.101 | 0.399 |
| UDP | SPSC | 0 | queue_hop | 77.400 | 2676.300 | 2806.100 |
| UDP | SPSC | 0 | receiver_dispatch | 0.000 | 0.101 | 0.200 |
| UDP | SPSC | 0 | scheduled_e2e | 175657.799 | 316328.000 | 317427.400 |
| UDP | SPSC | 0 | transport | 175480.300 | 316270.200 | 317353.600 |
| UDP | SPSC | 0 | validation | 0.000 | 0.100 | 0.100 |
| UDP | SPSC | 100000 | book | 0.100 | 0.300 | 1.200 |
| UDP | SPSC | 100000 | decode_adapter | 0.100 | 0.800 | 1.500 |
| UDP | SPSC | 100000 | e2e | 578.400 | 6842.500 | 14023.600 |
| UDP | SPSC | 100000 | handoff_wait | 0.100 | 0.200 | 0.299 |
| UDP | SPSC | 100000 | queue_hop | 0.300 | 99.700 | 622.000 |
| UDP | SPSC | 100000 | receiver_dispatch | 0.100 | 0.200 | 0.200 |
| UDP | SPSC | 100000 | scheduled_e2e | 581.400 | 8267.500 | 14632.000 |
| UDP | SPSC | 100000 | transport | 569.400 | 6836.900 | 14005.300 |
| UDP | SPSC | 100000 | validation | 0.000 | 0.100 | 0.100 |
