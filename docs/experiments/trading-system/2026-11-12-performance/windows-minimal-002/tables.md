# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W1/CAPACITY/0/false | AERON_IPC | 5 | 37276.22 [33652.11..38685.45] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15439.96 [15412.79..15497.77] | 0 |
| W1/CAPACITY/0/false | DIRECT | 5 | 45681.66 [38949.43..55012.50] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15569.81 [15437.88..15609.64] | 0 |
| W1/CAPACITY/0/false | SPSC | 5 | 37938.57 [31795.37..43064.38] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15524.60 [15510.60..15592.13] | 0 |
| W2/CAPACITY/0/false | AERON_IPC | 5 | 406.92 [396.83..434.15] | 406.92 [396.83..434.15] | n/a | n/a | n/a | 4256449.23 [4256404.84..4256639.39] | 0 |
| W2/CAPACITY/0/false | DIRECT | 5 | 405.34 [365.42..448.95] | 405.34 [365.42..448.95] | n/a | n/a | n/a | 4402427.90 [4402062.30..4402680.54] | 0 |
| W2/CAPACITY/0/false | SPSC | 5 | 441.28 [428.93..489.90] | 441.28 [428.93..489.90] | n/a | n/a | n/a | 4403090.24 [4401438.93..4403587.29] | 0 |
| W3/CAPACITY/0/false | AERON_IPC | 5 | 5168.34 [4748.11..7396.43] | 401.32 [296.15..499.67] | n/a | n/a | n/a | 292217.79 [257849.44..327619.91] | 0 |
| W3/CAPACITY/0/false | DIRECT | 5 | 81.36 [76.74..83.92] | 162.71 [153.47..167.83] | n/a | n/a | n/a | 14654544.41 [14649503.56..14655819.85] | 0 |
| W3/CAPACITY/0/false | SPSC | 5 | 12816.62 [8576.17..13355.40] | 31.41 [20.83..32.61] | n/a | n/a | n/a | 132228.02 [129849.03..159110.48] | 2099 |
