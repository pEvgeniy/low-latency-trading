# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W3/CAPACITY/0/true | AERON_IPC | 1 | 6093.48 [6093.48..6093.48] | 154.72 [154.72..154.72] | 534.01 [534.01..534.01] | 127598.59 [127598.59..127598.59] | 128057.34 [128057.34..128057.34] | 225577.75 [225577.75..225577.75] | 0 |
| W3/CAPACITY/0/true | DIRECT | 1 | 121.26 [121.26..121.26] | 242.53 [242.53..242.53] | 17334.27 [17334.27..17334.27] | 9363.45 [9363.45..9363.45] | 29048.83 [29048.83..29048.83] | 14649122.69 [14649122.69..14649122.69] | 0 |
