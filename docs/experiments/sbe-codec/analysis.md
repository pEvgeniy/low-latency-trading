# LLT-017.1 — SBE correctness и локальная стоимость decoding

8 ноября 2026. Windows 11 x64, Corretto 21.0.4, Intel Family 6 Model 183,
20 logical CPUs. Desktop run, affinity не задавалась, CPU topology и частоты
не контролировались. JMH 1.37, один thread, AverageTime, ns/op; 3 forks,
5x1s warmup + 5x1s measurement на метод, GC profiler. Только JMH JVM args
и --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED, стандартные GC/heap settings.

SBE generator 1.40.2 работает с Agrona 2.6.1 в отдельной configuration.
Generated Java compile/test/JMH/IPC runtime — Agrona 2.4.0. Effective classpaths
существующих Aeron examples/lab/tests также содержат 2.4.0; SbeTool вне runtime.
Проверка сохранена в [dependencies](verification/dependencies.txt).

Clean build PASS, 11 новых SBE tests: all-field round-trip, независимые expected
48 bytes, header/schema/template/version/block length/bounds, invalid values,
schema v0/v1 compatibility в обе стороны и flyweight reuse/lifetime.
IPC smoke проверил 10000 событий без per-event DTO и с полным drain.

| Benchmark | Mean ns/op | JMH error ± ns/op (99.9%) | Heap B/op |
|---|---:|---:|---:|
| manual40Body | 4.157 | 0.308 | 0.000028 |
| sbe40Body | 4.840 | 0.275 | 0.000033 |
| sbeHeaderValidationOnly | 3.429 | 0.268 | 0.000023 |

В этой серии SBE body дороже ручного body; интервалы JMH не пересекаются.

Body методы используют один 40-byte direct corpus из 256 различных events,
один BIG_ENDIAN buffer implementation и одинаковую сумму восьми fields.
SBE включает wrap/getters; manual — absolute getters. Header/field validation,
encode, payload generation, clock и transport исключены из обоих body методов.
Offset rotation/checksum входят. Header-only включает frame bounds и четыре
header fields, но не читает body. Это отдельная работа; timings не складываются
автоматически в предсказание E2E latency.

GC allocation около нуля относится к этим warmed benchmark paths. Источник
малого residual B/op без allocation profiling не установлен; это не whole-process
zero-allocation claim. Очень малые timings чувствительны к JIT, inlining,
горячему cache, loop/index/checksum и desktop noise. Assembly/CPU profiling
не выполнялось; причины различий не установлены. Это не p99/E2E latency.

Generated codecs не проверяют автоматически все application invariants.
Строгая v0 boundary проверяет header/length/values до primitive callback.
Compatibility tests используют generated actingVersion/blockLength API:
v1 читает v0 с null sourceId; v0 читает v1 root block длиной 44 bytes и пропускает
добавленное 4-byte поле.
Строгая v0 boundary не принимает v1 автоматически. Сохранённая ссылка на
flyweight после overwrite/rewrap читает новое событие; копия primitive стабильна.

Raw: [results.json](jmh-001/results.json), [JMH log](jmh-001/jmh.txt).
[Tests/build evidence](verification/test-summary.json), [методика и команды](README.md).
