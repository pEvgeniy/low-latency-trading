# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 5 | 596.32 [570.98..862.21] | 4.66 [4.46..6.74] | 566.78 [486.14..742.91] | 597688.32 [436469.76..653787.14] | 598736.90 [438042.62..654835.71] | 4614415.00 [2279883.16..4857458.33] | 0 |
| W3/CAPACITY/0/true | DIRECT | 5 | 199.62 [162.33..216.01] | 399.24 [324.66..432.01] | 6238.21 [5840.90..7221.25] | 5050.37 [4579.33..6184.96] | 9519.10 [8437.76..12091.39] | 3385398.97 [3385279.59..3390920.94] | 0 |
| W3/CAPACITY/0/true | SPSC | 5 | 262.02 [244.30..263.41] | 174.68 [162.86..175.61] | 3069.95 [2715.65..3348.48] | 4632.57 [3594.24..4804.61] | 7380.99 [6909.95..8151.04] | 5549.30 [4120.17..7575.78] | 2545 |
