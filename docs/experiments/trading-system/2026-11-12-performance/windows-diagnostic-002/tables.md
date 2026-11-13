# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 1 | 4266.53 [4266.53..4266.53] | 262.49 [262.49..262.49] | 1001.47 [1001.47..1001.47] | 14360.58 [14360.58..14360.58] | 18399.23 [18399.23..18399.23] | 252785.41 [252785.41..252785.41] | 0 |
| W3/CAPACITY/0/true | DIRECT | 1 | 72.60 [72.60..72.60] | 145.21 [145.21..145.21] | 29704.19 [29704.19..29704.19] | 16637.95 [16637.95..16637.95] | 52264.96 [52264.96..52264.96] | 14648823.78 [14648823.78..14648823.78] | 0 |
