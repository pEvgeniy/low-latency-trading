# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 5 | 674.65 [646.45..771.52] | 0.33 [0.32..0.38] | 2732.03 [2443.26..3014.66] | 10863247.36 [9302966.27..11056185.34] | 10871635.97 [9302966.27..11064573.95] | 676767.58 [649320.42..1961528.19] | 46161 |
