# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 5 | 595.32 [582.54..606.61] | 0.30 [0.29..0.43] | 2965.50 [2785.28..3346.43] | 11936989.18 [11718885.38..12280922.11] | 11936989.18 [11727273.98..12289310.72] | 1220934.62 [798733.42..1689990.80] | 47832 |
