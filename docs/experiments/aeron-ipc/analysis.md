# LLT-016.1 — локальные результаты

Дата: 8 ноября 2026. Windows 11 x64 (build26200), Intel Family6 Model183,
20 logical CPUs, Corretto21.0.4. Aeron1.50.4 / Agrona2.4.0, JNA5.17.0.
Publisher закреплён за logical CPU0, subscriber — CPU2; driver/conductor unpinned.
Физическая топология не установлена. JVM flags: только --add-opens для Agrona;
остальные heap/GC/JIT defaults. Это desktop experiment.

20 JVM завершены, во всех received==fragments==count: всего55 млн измеренных
сообщений, strict sequence и full-field validation PASS. Max payload=1376 bytes,
каждый40-byte callback unfragmented. CLOSED/MAX_POSITION_EXCEEDED=0.
Correctness: clean build PASS;8 новых Aeron tests, включая управляемое
прекращение polling для обоих API, startup failure и bounded deadline.

Ниже median [min; max] по пяти JVM. Latency в µs, throughput в msg/s,
allocation в heap B/s. p50/p99/p99.9 и max считаются внутри каждой JVM;
median maxima не является максимумом объединённой выборки.

## 100K msg/s

| Metric | offer() | tryClaim() |
|---|---:|---:|
| Throughput msg/s | 99806.218 [99764.313; 99857.962] | 99824.226 [99557.802; 99962.650] |
| Duration s | 5.010 [5.007; 5.012] | 5.009 [5.002; 5.022] |
| p50 µs | 0.200 [0.200; 0.200] | 0.200 [0.100; 0.200] |
| p99 µs | 52.200 [51.300; 67.200] | 63.600 [37.200; 76.300] |
| p99.9 µs | 3151.800 [1058.900; 11237.900] | 5882.400 [363.400; 10925.200] |
| max µs | 16085.800 [15938.100; 16501.700] | 17115.500 [15932.000; 20103.700] |
| Publisher CPU % | 98.204 [96.998; 98.920] | 98.263 [95.275; 98.682] |
| Subscriber CPU % | 99.161 [98.245; 99.546] | 98.051 [90.446; 98.648] |
| Publisher allocation B/s | 11.174 [0.000; 11.184] | 7.969 [0.000; 7.997] |
| Subscriber allocation B/s | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |
| BACK_PRESSURED count | 51186070.000 [50231380.000; 53339919.000] | 47783898.000 [31748245.000; 57384241.000] |
| ADMIN_ACTION count | 733.000 [733.000; 733.000] | 733.000 [733.000; 733.000] |
| NOT_CONNECTED count | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |

## Unpaced

| Metric | offer() | tryClaim() |
|---|---:|---:|
| Throughput msg/s | 673074.063 [521861.466; 827218.192] | 1155469.962 [495266.981; 2034695.050] |
| Duration s | 7.429 [6.044; 9.581] | 4.327 [2.457; 10.096] |
| p50 µs | 0.200 [0.200; 0.200] | 0.200 [0.200; 0.200] |
| p99 µs | 50.200 [46.300; 54.500] | 35.700 [27.000; 39.800] |
| p99.9 µs | 103.100 [91.100; 106.400] | 92.600 [89.000; 124.000] |
| max µs | 18895.400 [16609.700; 24655.700] | 19965.700 [15711.700; 26748.500] |
| Publisher CPU % | 98.605 [97.973; 98.806] | 97.131 [96.656; 98.279] |
| Subscriber CPU % | 99.067 [97.714; 99.267] | 97.130 [90.454; 98.553] |
| Publisher allocation B/s | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |
| Subscriber allocation B/s | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |
| BACK_PRESSURED count | 117746076.000 [93192513.000; 151172177.000] | 62962227.000 [32350426.000; 164446831.000] |
| ADMIN_ACTION count | 7331.000 [7331.000; 7331.000] | 7331.000 [7331.000; 7331.000] |
| NOT_CONNECTED count | 0.000 [0.000; 0.000] | 0.000 [0.000; 0.000] |

## Интерпретация и ограничения

BACK_PRESSURED здесь не означает потерю: retry сохраняет payload/timestamp,
а subscriber проверил непрерывную последовательность до самого tail.
ADMIN_ACTION учитывает служебные переходы publication; число попыток зависит
от spin policy и scheduling, это не число потерянных сообщений.

100K pacing использует10µs interval и spin для коротких ожиданий, поэтому
низкая нагрузка по messages не обещает низкого CPU. Для tiny40-byte сообщений
эти результаты не следует превращать в универсальный выигрыш tryClaim/offer:
пять desktop forks, placement, warmup и tails ограничивают вывод.
Причины различий latency/throughput здесь не профилировались.

Worker allocation исключает direct/mapped memory и служебные threads Aeron.
Нулевой delta subscriber не доказывает zero-allocation всей системы.
CPU counter Windows имеет грубую resolution; короткие unpaced runs особенно
чувствительны к округлению. Два unpaced warmup с новыми worker/driver перед
measurement не гарантируют steady state. Latency не включает опоздание
генератора относительно расписания; это publication-to-handler distribution.

Raw: [results.csv](run-003/results.csv),
[environment](run-003/environment.json).
В run-001 сохранён сбой runner при записи java -version через stderr в
PowerShell5.1; run-002 содержит один успешный JVM run, который runner ошибочно
отметил failed из-за недоступного ExitCode без удержания process.Handle.
Оба runner defects исправлены до основной серии run-003; предварительный
run не включён в таблицы. Runtime Aeron ошибок в его stderr нет.
Методика и команды: [README](README.md).
