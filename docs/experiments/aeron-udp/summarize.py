"""Per-JVM medians and ranges; percentiles are never pooled across runs."""
import csv
from pathlib import Path
import statistics
import sys

directory = Path(sys.argv[1])
with (directory / 'results.csv').open(encoding='utf-8-sig') as stream:
    rows = list(csv.DictReader(stream))
if len(rows) != 10:
    raise ValueError('Expected 10 completed JVMs')
for row in rows:
    if (int(row['received']) != int(row['count']) or int(row['fragments']) != int(row['count'])
            or any(int(row[key]) for key in ('missing', 'driver_errors', 'invalid_packets',
                                            'closed', 'max_position_exceeded'))):
        raise ValueError('Incorrect or failed run')
groups = [[r for r in rows if r['scenario'] == scenario] for scenario in ('U1', 'U2')]
if any(len(group) != 5 for group in groups):
    raise ValueError('Expected five JVMs per scenario')
metrics = [
    ('Throughput msg/s', 'throughput_msg_s', 1), ('Duration s', 'seconds', 1),
    ('p50 µs', 'p50_ns', 1000), ('p99 µs', 'p99_ns', 1000),
    ('p99.9 µs', 'p999_ns', 1000), ('max µs', 'max_ns', 1000),
    ('Publisher CPU %', 'publisher_cpu_pct', 1), ('Subscriber CPU %', 'subscriber_cpu_pct', 1),
    ('Publisher heap allocation B/s', 'publisher_B_s', 1),
    ('Subscriber heap allocation B/s', 'subscriber_B_s', 1),
    ('BACK_PRESSURED attempts', 'back_pressured', 1), ('ADMIN_ACTION attempts', 'admin_action', 1),
]
out = [
    '# LLT-016.2 — Aeron UDP reliable: локальные результаты', '',
    'Дата: 8 ноября 2026. Windows 11 x64 build 26200, Intel Family 6 Model 183,',
    '20 logical CPUs; Corretto 21.0.4, Aeron 1.50.4 / Agrona 2.4.0, JNA 5.17.0.',
    'JVM flags: --add-opens для Agrona; остальные GC/heap/JIT defaults.',
    'Publisher закреплён за logical CPU 0, subscriber — CPU 2; physical topology',
    'не установлена. Один SHARED driver и conductor unpinned.', '',
    'U1/U2 выполнены без искусственных потерь, только offer(), UDP reliable=true',
    'через IPv4 loopback, term 64 KiB, default MTU/socket settings. Два unpaced',
    'warmup по 200000 сообщений, новые driver/workers перед measurement.',
    'Пять fresh JVM на scenario, всего 10 JVM последовательно.', '',
    f'Все {sum(int(r["received"]) for r in rows):,} измеренных сообщений доставлены: received=fragments=count,',
    'missing=0, strict sequence/full-field validation PASS. Max payload 1376 bytes,',
    'каждый callback unfragmented. CLOSED/MAX_POSITION_EXCEEDED/ERRORS/INVALID_PACKETS=0.', '',
    'Таблица: median [min; max] по пяти JVM. Percentiles рассчитаны внутри каждой',
    'JVM; median max — median пяти максимумов, не общий максимум.', '',
    '| Metric | U1: 100K msg/s | U2: unpaced |', '|---|---:|---:|',
]
for label, key, scale in metrics:
    cells = []
    for group in groups:
        values = [float(row[key]) / scale for row in group]
        cells.append(f'{statistics.median(values):.3f} [{min(values):.3f}; {max(values):.3f}]')
    out.append(f'| {label} | ' + ' | '.join(cells) + ' |')
out += ['', 'Transport counters: суммы по пяти JVM каждого scenario (не pooled latency).', '',
        '| Counter | U1 total | U2 total |', '|---|---:|---:|']
for key in ('nak_sent', 'nak_received', 'retransmits_sent', 'retransmitted_bytes', 'loss_gap_fills',
            'loss_report_entries', 'loss_observations', 'loss_bytes', 'driver_errors', 'invalid_packets'):
    out.append('| ' + key + ' | ' + ' | '.join(str(sum(int(r[key]) for r in group)) for group in groups) + ' |')
out += [
    '', 'Driver before/after/delta, включая bytes/flow control/short sends/timeouts,',
    'сохранены отдельно для каждой JVM в *.driver.csv. Worker CPU не включает',
    'sender/receiver MediaDriver: для UDP эти threads выполняют transport work.',
    'Коды offer отражают попытки, не lost messages; ADMIN_ACTION связан со',
    'служебными переходами publication. Backpressure ожидание входит в latency.', '',
    'Application-gap integration test PASS: publisher пропустил business sequence 50,',
    'доставлено 99 сообщений, validator зафиксировал expected=50/observed=51 и missing=1.',
    'NAK/retransmits/loss-report/errors=0. Strict validator отдельно проверен на',
    'fail-fast и отсутствие мутации при gap. Это application gap поверх непрерывного',
    'transport log; Aeron не может восстановить сообщение, которое не публиковалось.', '',
    'Transport loss injection и reliable=false сравнение **не выполнены**:',
    'готового isolated Linux/veth/netns environment нет. Docker engine недоступен,',
    'сложный стенд не создавался. [Проверка среды](environment-probe.md).',
    'Эти baseline runs не доказывают recovery под заданной вероятностью потерь',
    'и не дают причинного сравнения recovery tails. Control packet loss не исследована.', '',
    'Ограничения: desktop scheduling и непинненные driver/conductor, короткие warmup,',
    'coarse Windows CPU counters, latency без scheduled-arrival lateness. Heap',
    'allocation относится к workers, исключает driver и direct/mapped memory.',
    'Причины tail latency без loss evidence не следует приписывать retransmission.',
    'Данные IPC из LLT-016.1 не образуют одновременный контролируемый A/B с этим UDP run.', '',
    f'Raw: [results.csv]({directory.name}/results.csv), [environment]({directory.name}/environment.json),',
    f'[verification]({directory.name}/verification/test-summary.json).',
    '[Контракт и воспроизведение](README.md).', '',
]
(directory.parent / 'analysis.md').write_text('\n'.join(out), encoding='utf-8')
