"""Audit every final trace; aggregate independent JVMs without pooling trace percentiles."""
import csv
import hashlib
import json
from pathlib import Path
import statistics as stats

OUT = Path(__file__).resolve().parent


def props(path):
    return dict(line.split('=', 1) for line in path.read_text().splitlines()
                if line and not line.startswith('#') and '=' in line)


def write(name, rows):
    with (OUT / name).open('w', newline='') as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0])); w.writeheader(); w.writerows(rows)


rows = []; all_windows = []; checksum = None; verified = 0
for fork in sorted((OUT / 'raw').iterdir()):
    assert json.loads((fork / 'exit.json').read_text())['exit_code'] == 0
    series, number = fork.name.split('-'); assert series in ['scheduled', 'unpaced']
    sequence = list(csv.DictReader((fork / 'sequence.csv').open())); assert len(sequence) == 8
    for phase in sequence:
        directory = fork / (phase['phase'] + '-' + phase['index']); p = props(directory / 'summary.properties')
        assert p['correctness'] == 'PASS'
        assert p['ordersSent'] == p['ordersCompleted'] == p['fills'] == '50000'
        assert p['outstanding'] == p['gatewayQueuedAtEnd'] == p['rejected'] == p['notSent'] == p['droppedExternal'] == '0'
        digest = hashlib.sha256((directory / 'verified-authority.bin').read_bytes()).hexdigest()
        assert digest == phase['checksum'] == p['checksum']
        if checksum is None: checksum = digest
        assert checksum == digest; verified += 1
        windows = list(csv.DictReader((directory / 'windows.csv').open()))
        assert len(windows) == 50
        assert sum(int(w['elapsed_nanos']) for w in windows) == int(p['elapsedNanos'])
        assert sum(int(w['allocated_bytes']) for w in windows) == int(p['tradingOwnerAllocatedBytes'])
        expected = 0
        for w in windows:
            assert int(w['from_inclusive']) == expected
            assert int(w['to_exclusive']) - expected == 1000
            expected = int(w['to_exclusive'])
            all_windows.append(dict(fork=fork.name, series=series, phase=phase['phase'], repeat=int(phase['index']), **w))
        assert expected == 50000
        latency = {r['metric']: r for r in csv.DictReader((directory / 'latencies.csv').open())}
        assert latency['fullCycle']['count'] == latency['scheduledFullCycle']['count'] == '50000'
        cpu = props(directory / 'owner-cpu.properties')
        row = dict(fork=fork.name, series=series, phase=phase['phase'], repeat=int(phase['index']), count=50000,
                   elapsed_ms=int(p['elapsedNanos'])/1e6, us_per_event=int(p['elapsedNanos'])/50000e3,
                   bytes_per_event=int(p['tradingOwnerAllocatedBytes'])/50000, drain_ms=int(p['drainNanos'])/1e6,
                   gc_count=int(p['gcCount']), gc_reported_ms=int(p['gcCollectionMillis']),
                   cpu_ms=int(cpu['ownerCpuNanos'])/1e6,
                   first_window_us_per_event=int(windows[0]['elapsed_nanos'])/1e6,
                   last_window_us_per_event=int(windows[-1]['elapsed_nanos'])/1e6,
                   first_window_bytes_per_event=int(windows[0]['allocated_bytes'])/1000,
                   last_window_bytes_per_event=int(windows[-1]['allocated_bytes'])/1000,
                   compilation_reported_ms=sum(int(w['compilation_millis']) for w in windows), checksum=digest)
        for metric in ['fullCycle', 'scheduledFullCycle', 'ingress']:
            for q in ['p50_us', 'p99_us', 'p999_us', 'max_us']:
                row[metric + '_' + q] = float(latency[metric][q])
        rows.append(row)
assert len(rows) == verified == 48
forks = []
keys = [k for k in rows[0] if k not in ['fork', 'series', 'phase', 'repeat', 'count', 'checksum']]
for series in ['scheduled', 'unpaced']:
    for number in range(3):
        selected = [r for r in rows if r['fork'] == f'{series}-{number}' and r['phase'] == 'measurement']
        assert len(selected) == 3
        forks.append(dict(series=series, fork=number, **{k:stats.median(r[k] for r in selected) for k in keys}))
summary = {}
for series in ['scheduled', 'unpaced']:
    late = [r for r in rows if r['series'] == series and r['phase'] == 'measurement']
    summary[series] = {k:dict(median_of_fork_medians=stats.median(r[k] for r in forks if r['series'] == series),
                               min=min(r[k] for r in late), max=max(r[k] for r in late)) for k in keys}
scheduled = [r for r in rows if r['series'] == 'scheduled' and r['phase'] == 'measurement']
unpaced = [r for r in rows if r['series'] == 'unpaced' and r['phase'] == 'measurement']
acceptance = dict(unpaced_mean_below_100_us_all_9=all(r['us_per_event'] < 100 for r in unpaced),
                  scheduled_p99_below_1ms_all_9=all(r['scheduledFullCycle_p99_us'] < 1000 for r in scheduled),
                  scheduled_p99_passing_traces=sum(r['scheduledFullCycle_p99_us'] < 1000 for r in scheduled),
                  correctness_all_48=True, no_losses_all_48=True,
                  note='Finite5s traces, fresh business state between traces; not a continuous45s test or proof of bounded long-run memory.')
manifest = json.loads((OUT / 'committed/sha256.json').read_text())
for relative, sha in manifest.items():
    assert hashlib.sha256((OUT / 'committed' / relative).read_bytes()).hexdigest() == sha, relative
result = dict(environment=json.loads((OUT/'environment.json').read_text()), summary=summary, acceptance=acceptance,
              verified_authority_binaries=verified, verified_manifest_entries=len(manifest), checksum=checksum,
              test_totals=json.loads((OUT/'test-totals.json').read_text()))
write('traces.csv', rows); write('forks.csv', forks); write('windows.csv', all_windows)
(OUT / 'analysis.json').write_text(json.dumps(result, indent=2))
print(json.dumps(result, indent=2))
