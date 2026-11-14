"""Render the isolated three-method JMH series, preserving JMH's uncertainty and units."""
import json
from pathlib import Path
import sys

directory = Path(sys.argv[1])
rows = json.loads((directory / 'results.json').read_text(encoding='utf-8'))
if len(rows) != 3:
    raise ValueError('Expected three SBE benchmarks')
methods = {row['benchmark'].rsplit('.', 1)[-1]: row for row in rows}
out = [
    '# LLT-017.1 — SBE correctness и локальная стоимость decoding', '',
    '8 ноября 2026. Windows 11 x64, Corretto 21.0.4, Intel Family 6 Model 183,',
    '20 logical CPUs. Desktop run, affinity не задавалась, CPU topology и частоты',
    'не контролировались. JMH 1.37, один thread, AverageTime, ns/op; 3 forks,',
    '5x1s warmup + 5x1s measurement на метод, GC profiler. Только JMH JVM args',
    'и --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED, стандартные GC/heap settings.', '',
    'SBE generator 1.40.2 работает с Agrona 2.6.1 в отдельной configuration.',
    'Generated Java compile/test/JMH/IPC runtime — Agrona 2.4.0. Effective classpaths',
    'существующих Aeron examples/lab/tests также содержат 2.4.0; SbeTool вне runtime.',
    'Проверка сохранена в [dependencies](verification/dependencies.txt).', '',
    'Clean build PASS, 11 новых SBE tests: all-field round-trip, независимые expected',
    '48 bytes, header/schema/template/version/block length/bounds, invalid values,',
    'schema v0/v1 compatibility в обе стороны и flyweight reuse/lifetime.',
    'IPC smoke проверил 10000 событий без per-event DTO и с полным drain.', '',
    '| Benchmark | Mean ns/op | JMH error ± ns/op (99.9%) | Heap B/op |',
    '|---|---:|---:|---:|',
]
for name in ('manual40Body', 'sbe40Body', 'sbeHeaderValidationOnly'):
    row = methods[name]
    metric = row['primaryMetric']
    if metric['scoreUnit'] != 'ns/op' or row['forks'] != 3:
        raise ValueError('Unexpected JMH configuration')
    allocation = row['secondaryMetrics']['gc.alloc.rate.norm']['score']
    out.append(f'| {name} | {metric["score"]:.3f} | {metric["scoreError"]:.3f} | {allocation:.6f} |')
manual = methods['manual40Body']['primaryMetric']
sbe = methods['sbe40Body']['primaryMetric']
if manual['scoreConfidence'][1] < sbe['scoreConfidence'][0]:
    conclusion = 'В этой серии SBE body дороже ручного body; интервалы JMH не пересекаются.'
elif sbe['scoreConfidence'][1] < manual['scoreConfidence'][0]:
    conclusion = 'В этой серии SBE body дешевле ручного body; интервалы JMH не пересекаются.'
else:
    conclusion = 'Интервалы JMH body methods пересекаются; устойчивый выигрыш по этой серии не установлен.'
out += [
    '', conclusion, '',
    'Body методы используют один 40-byte direct corpus из 256 различных events,',
    'один BIG_ENDIAN buffer implementation и одинаковую сумму восьми fields.',
    'SBE включает wrap/getters; manual — absolute getters. Header/field validation,',
    'encode, payload generation, clock и transport исключены из обоих body методов.',
    'Offset rotation/checksum входят. Header-only включает frame bounds и четыре',
    'header fields, но не читает body. Это отдельная работа; timings не складываются',
    'автоматически в предсказание E2E latency.', '',
    'GC allocation около нуля относится к этим warmed benchmark paths. Источник',
    'малого residual B/op без allocation profiling не установлен; это не whole-process',
    'zero-allocation claim. Очень малые timings чувствительны к JIT, inlining,',
    'горячему cache, loop/index/checksum и desktop noise. Assembly/CPU profiling',
    'не выполнялось; причины различий не установлены. Это не p99/E2E latency.', '',
    'Generated codecs не проверяют автоматически все application invariants.',
    'Строгая v0 boundary проверяет header/length/values до primitive callback.',
    'Compatibility tests используют generated actingVersion/blockLength API:',
    'v1 читает v0 с null sourceId; v0 читает v1 root block длиной 44 bytes и пропускает',
    'добавленное 4-byte поле.',
    'Строгая v0 boundary не принимает v1 автоматически. Сохранённая ссылка на',
    'flyweight после overwrite/rewrap читает новое событие; копия primitive стабильна.', '',
    f'Raw: [results.json]({directory.name}/results.json), [JMH log]({directory.name}/jmh.txt).',
    '[Tests/build evidence](verification/test-summary.json), [методика и команды](README.md).', '',
]
(directory.parent / 'analysis.md').write_text('\n'.join(out), encoding='utf-8')
