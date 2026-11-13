# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 5 | 574.26 [558.74..850.81] | 4.49 [4.37..6.65] | 592.38 [492.54..660.99] | 620756.99 [497287.17..767033.34] | 621805.57 [499646.46..767557.63] | 3805591.88 [2683809.59..4768815.98] | 0 |
| W3/CAPACITY/0/true | DIRECT | 5 | 176.66 [161.37..202.15] | 353.31 [322.75..404.31] | 6619.14 [5849.09..7995.39] | 5890.05 [4833.28..6696.96] | 10764.29 [9043.97..12681.22] | 3390942.47 [3385296.28..3391031.98] | 0 |
| W3/CAPACITY/0/true | SPSC | 5 | 230.20 [212.81..254.94] | 153.47 [141.87..169.96] | 3309.57 [2758.66..3635.20] | 4694.02 [4329.47..5070.85] | 8249.34 [7086.08..8290.30] | 5188.58 [4120.41..5488.38] | 2545 |
