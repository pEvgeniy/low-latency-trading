"""Verify phase outputs and report medians within each independent diagnostic JVM."""
from collections import Counter
import csv
import hashlib
import json
from pathlib import Path
import statistics
import sys

out = Path(sys.argv[1])
rows, forks, excluded = [], [], []
for fork in sorted((out / 'raw').iterdir()):
    if not fork.is_dir():
        continue
    if not (fork / 'exit.json').exists():
        excluded.append(dict(run=fork.name, reason='Interrupted orchestration; exit code unavailable; excluded from comparison.'))
        continue
    assert json.loads((fork / 'exit.json').read_text())['exit_code'] == 0
    phases = list(csv.DictReader((fork / 'sequence.csv').open()))
    analyses = json.loads((fork / 'analysis.json').read_text())['phases'] if (fork / 'analysis.json').exists() else []
    phases_by_name = {p['run']: p for p in analyses}
    for phase in phases:
        name = phase['phase'] + '-' + phase['index']; directory = fork / name
        props = dict(line.split('=', 1) for line in (directory / 'summary.properties').read_text().splitlines()
                     if line and not line.startswith('#') and '=' in line)
        assert props['correctness'] == 'PASS' and props['ordersSent'] == props['ordersCompleted'] == props['fills'] == '2048'
        assert props['outstanding'] == props['gatewayQueuedAtEnd'] == props['rejected'] == props['notSent'] == props['droppedExternal'] == '0'
        assert hashlib.sha256((directory / 'verified-authority.bin').read_bytes()).hexdigest() == props['checksum']
        if (directory / 'owner-cpu.properties').exists():
            cpu = dict(line.split('=', 1) for line in (directory / 'owner-cpu.properties').read_text().splitlines())
            owner = int(cpu['ownerCpuNanos'])
            assert cpu['measuredElapsedNanos'] == props['elapsedNanos']
        else:
            owner = round(phases_by_name[name]['owner_cpu_ms'] * 1e6)
        with (directory / 'windows.csv').open() as f:
            windows = list(csv.DictReader(f))
        row = dict(fork=fork.name, run=name, checksum=props['checksum'], wall_ms=int(props['elapsedNanos']) / 1e6,
                   cpu_ms=owner / 1e6, cpu_fraction=owner / int(props['elapsedNanos']), us_per_event=int(props['elapsedNanos']) / 2048e3,
                   bytes_per_event=int(props['tradingOwnerAllocatedBytes']) / 2048, gc_ms=int(props['gcCollectionMillis']),
                   compilation_ms=sum(int(w['compilation_millis']) for w in windows))
        rows.append(row)
    early = next(r for r in rows if r['fork'] == fork.name and r['run'] == 'prewarm-0')
    late = [r for r in rows if r['fork'] == fork.name and r['run'].startswith('measurement')]
    medians = {key: statistics.median(r[key] for r in late) for key in ['wall_ms', 'cpu_ms', 'cpu_fraction', 'us_per_event', 'bytes_per_event', 'gc_ms', 'compilation_ms']}
    categories = Counter()
    for p in analyses:
        if p['run'].startswith('measurement'):
            categories.update(p['categories'])
    forks.append(dict(fork=fork.name, role='exploratory prior binary' if fork.name == 'default-0' else 'controlled',
                      first_trace_wall_ms=early['wall_ms'], first_trace_cpu_ms=early['cpu_ms'], late_medians=medians,
                      late_samples=categories, sample_count=sum(categories.values())))
assert len({r['checksum'] for r in rows}) == 1
verified = 0
for name in ['instrumented', 'instrumented-control']:
    root = out / name
    for relative, expected in json.loads((root / 'sha256.json').read_text()).items():
        assert hashlib.sha256((root / relative).read_bytes()).hexdigest() == expected, relative
        verified += 1
with (out / 'summary.csv').open('w', newline='') as f:
    writer = csv.DictWriter(f, fieldnames=list(rows[0])); writer.writeheader(); writer.writerows(rows)
result = dict(forks=forks, excluded=excluded, verified_manifest_entries=verified, verified_authority_files=len(rows), checksum=rows[0]['checksum'])
(out / 'comparison.json').write_text(json.dumps(result, indent=2))
print(json.dumps(result, indent=2))
