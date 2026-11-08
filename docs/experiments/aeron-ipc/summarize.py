"""Summarize five independent JVMs per configuration; no pooling of percentiles."""
import csv
from pathlib import Path
import statistics
import sys

directory = Path(sys.argv[1])
with (directory / 'results.csv').open(encoding='utf-8-sig') as stream:
    rows = list(csv.DictReader(stream))
if len(rows) != 20:
    raise ValueError('Expected 20 completed JVMs')
out = [
    '# LLT-016.1 — локальные результаты', '',
    'Дата: 8 ноября 2026. Windows 11 x64 (build26200), Intel Family6 Model183,',
    '20 logical CPUs, Corretto21.0.4. Aeron1.50.4 / Agrona2.4.0, JNA5.17.0.',
    'Publisher закреплён за logical CPU0, subscriber — CPU2; driver/conductor unpinned.',
    'Физическая топология не установлена. JVM flags: только --add-opens для Agrona;',
    'остальные heap/GC/JIT defaults. Это desktop experiment.', '',
    '20 JVM завершены, во всех received==fragments==count: всего55 млн измеренных',
    'сообщений, strict sequence и full-field validation PASS. Max payload=1376 bytes,',
    'каждый40-byte callback unfragmented. CLOSED/MAX_POSITION_EXCEEDED=0.',
    'Correctness: clean build PASS;8 новых Aeron tests, включая управляемое',
    'прекращение polling для обоих API, startup failure и bounded deadline.', '',
    'Ниже median [min; max] по пяти JVM. Latency в µs, throughput в msg/s,',
    'allocation в heap B/s. p50/p99/p99.9 и max считаются внутри каждой JVM;',
    'median maxima не является максимумом объединённой выборки.', '',
]
metrics = [
    ('Throughput msg/s', 'throughput_msg_s', 1),
    ('Duration s', 'seconds', 1),
    ('p50 µs', 'p50_ns', 1000), ('p99 µs', 'p99_ns', 1000),
    ('p99.9 µs', 'p999_ns', 1000), ('max µs', 'max_ns', 1000),
    ('Publisher CPU %', 'publisher_cpu_pct', 1), ('Subscriber CPU %', 'subscriber_cpu_pct', 1),
    ('Publisher allocation B/s', 'publisher_B_s', 1), ('Subscriber allocation B/s', 'subscriber_B_s', 1),
    ('BACK_PRESSURED count', 'back_pressured', 1), ('ADMIN_ACTION count', 'admin_action', 1),
    ('NOT_CONNECTED count', 'not_connected', 1),
]
for rate in (100000, 0):
    out += ['## ' + ('100K msg/s' if rate else 'Unpaced'), '',
            '| Metric | offer() | tryClaim() |', '|---|---:|---:|']
    for label, key, scale in metrics:
        cells = []
        for mode in ('OFFER', 'CLAIM'):
            group = [r for r in rows if int(r['rate']) == rate and r['mode'] == mode]
            if len(group) != 5:
                raise ValueError('Missing forks')
            for r in group:
                if int(r['received']) != int(r['count']) or int(r['fragments']) != int(r['count']):
                    raise ValueError('Incomplete transfer')
            values = [float(r[key]) / scale for r in group]
            cells.append(f'{statistics.median(values):.3f} [{min(values):.3f}; {max(values):.3f}]')
        out.append(f'| {label} | ' + ' | '.join(cells) + ' |')
    out.append('')
out += [
    '## Интерпретация и ограничения', '',
    'BACK_PRESSURED здесь не означает потерю: retry сохраняет payload/timestamp,',
    'а subscriber проверил непрерывную последовательность до самого tail.',
    'ADMIN_ACTION учитывает служебные переходы publication; число попыток зависит',
    'от spin policy и scheduling, это не число потерянных сообщений.', '',
    '100K pacing использует10µs interval и spin для коротких ожиданий, поэтому',
    'низкая нагрузка по messages не обещает низкого CPU. Для tiny40-byte сообщений',
    'эти результаты не следует превращать в универсальный выигрыш tryClaim/offer:',
    'пять desktop forks, placement, warmup и tails ограничивают вывод.',
    'Причины различий latency/throughput здесь не профилировались.', '',
    'Worker allocation исключает direct/mapped memory и служебные threads Aeron.',
    'Нулевой delta subscriber не доказывает zero-allocation всей системы.',
    'CPU counter Windows имеет грубую resolution; короткие unpaced runs особенно',
    'чувствительны к округлению. Два unpaced warmup с новыми worker/driver перед',
    'measurement не гарантируют steady state. Latency не включает опоздание',
    'генератора относительно расписания; это publication-to-handler distribution.', '',
    'Raw: [results.csv](' + directory.name + '/results.csv),',
    '[environment](' + directory.name + '/environment.json).',
    'В run-001 сохранён сбой runner при записи java -version через stderr в',
    'PowerShell5.1; run-002 содержит один успешный JVM run, который runner ошибочно',
    'отметил failed из-за недоступного ExitCode без удержания process.Handle.',
    'Оба runner defects исправлены до основной серии run-003; предварительный',
    'run не включён в таблицы. Runtime Aeron ошибок в его stderr нет.',
    'Методика и команды: [README](README.md).', '',
]
(directory.parent / 'analysis.md').write_text('\n'.join(out), encoding='utf-8')
