# LLT-024.2: measured finite traces

Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.
p99.9 has only N/1000 tail observations. Short traces do not establish steady state.

| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| W1/CAPACITY/0/false | AERON_IPC | 5 | 31389.57 [28919.12..34794.84] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15455.71 [15422.03..15500.02] | 0 |
| W1/CAPACITY/0/false | DIRECT | 5 | 44282.71 [32344.72..48704.73] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15518.14 [15424.99..15586.00] | 0 |
| W1/CAPACITY/0/false | SPSC | 5 | 31660.64 [28133.34..40505.53] | 0.00 [0.00..0.00] | n/a | n/a | n/a | 15529.34 [15485.35..15597.50] | 0 |
| W2/CAPACITY/0/false | AERON_IPC | 5 | 533.29 [465.93..544.10] | 533.29 [465.93..544.10] | n/a | n/a | n/a | 4256519.00 [4256396.46..4256780.05] | 0 |
| W2/CAPACITY/0/false | DIRECT | 5 | 484.48 [465.69..504.62] | 484.48 [465.69..504.62] | n/a | n/a | n/a | 4402675.72 [4399548.30..4403031.19] | 0 |
| W2/CAPACITY/0/false | SPSC | 5 | 494.73 [487.72..531.82] | 494.73 [487.72..531.82] | n/a | n/a | n/a | 4401683.00 [4400596.87..4403815.90] | 0 |
| W3/CAPACITY/0/false | AERON_IPC | 5 | 4980.85 [4264.47..6555.67] | 347.74 [264.54..379.99] | n/a | n/a | n/a | 272036.95 [230299.71..295188.20] | 0 |
| W3/CAPACITY/0/false | DIRECT | 5 | 123.88 [117.14..129.87] | 247.76 [234.28..259.74] | n/a | n/a | n/a | 14655544.55 [14648503.52..14656294.32] | 0 |
| W3/CAPACITY/0/false | SPSC | 5 | 9235.24 [7929.17..11209.61] | 28.40 [21.91..79.19] | n/a | n/a | n/a | 153990.58 [128134.75..175345.78] | 2010 |
