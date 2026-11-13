"""Compare independent warmed JVM forks; verify precise probe counts and immutable artifacts."""
import csv
import hashlib
import json
from pathlib import Path
import statistics
import sys

out = Path(sys.argv[1]); rows = []; forks = []; probe_summaries = []; windows_and_tails = []
series = sys.argv[2] if len(sys.argv) > 2 else 'scheduled'
assert series in ['scheduled', 'unpaced']
prefix = '' if series == 'scheduled' else 'unpaced-'
for fork in sorted((out / ('raw' if series == 'scheduled' else 'raw-unpaced')).iterdir()):
    assert json.loads((fork / 'exit.json').read_text())['exit_code'] == 0, fork
    kind, index, variant = fork.name.split('-'); index = int(index)
    for phase in csv.DictReader((fork / 'sequence.csv').open()):
        directory = fork / (phase['phase'] + '-' + phase['index'])
        props = dict(line.split('=', 1) for line in (directory / 'summary.properties').read_text().splitlines()
                     if line and not line.startswith('#') and '=' in line)
        assert props['correctness'] == 'PASS'
        assert props['ordersSent'] == props['ordersCompleted'] == props['fills'] == '2048'
        assert props['outstanding'] == props['gatewayQueuedAtEnd'] == props['rejected'] == props['notSent'] == props['droppedExternal'] == '0'
        assert hashlib.sha256((directory / 'verified-authority.bin').read_bytes()).hexdigest() == props['checksum']
        with (directory / 'windows.csv').open() as f:
            windows = list(csv.DictReader(f))
        assert len(windows) == 8
        assert sum(int(w['elapsed_nanos']) for w in windows) == int(props['elapsedNanos'])
        assert sum(int(w['allocated_bytes']) for w in windows) == int(props['tradingOwnerAllocatedBytes'])
        with (directory / 'latencies.csv').open() as f:
            latencies = {r['metric']: r for r in csv.DictReader(f)}
        if kind == 'timing' and phase['phase'] == 'measurement':
            windows_and_tails.append(dict(fork=fork.name, variant=variant, repeat=int(phase['index']),
                first_window_us_per_event=int(windows[0]['elapsed_nanos']) / 256e3,
                last_window_us_per_event=int(windows[-1]['elapsed_nanos']) / 256e3,
                first_window_bytes_per_event=int(windows[0]['allocated_bytes']) / 256,
                last_window_bytes_per_event=int(windows[-1]['allocated_bytes']) / 256,
                fullCycle_p99_us=float(latencies['fullCycle']['p99_us']),
                scheduledFullCycle_p99_us=float(latencies['scheduledFullCycle']['p99_us'])))
        rows.append(dict(fork=fork.name, kind=kind, pair=index, variant=variant, phase=phase['phase'], index=int(phase['index']),
                         elapsed_ms=int(props['elapsedNanos']) / 1e6, us_per_event=int(props['elapsedNanos']) / 2048e3,
                         bytes_per_event=int(props['tradingOwnerAllocatedBytes']) / 2048, checksum=props['checksum']))
        if kind == 'probe' and phase['phase'] == 'measurement':
            with (directory / 'transactions.csv').open() as f:
                windows = list(csv.DictReader(f))
            for op in ['copy', 'calculate', 'commit']:
                expected_calls = 0 if op == 'copy' else 6144
                expected_entries = 10_240 if op == 'calculate' else 0
                assert sum(int(w[op + '_calls']) for w in windows) == expected_calls
                assert sum(int(w[op + '_entries']) for w in windows) == expected_entries
                probe_summaries.append(dict(variant=variant, repeat=int(phase['index']), operation=op,
                    calls=sum(int(w[op + '_calls']) for w in windows), entries=sum(int(w[op + '_entries']) for w in windows),
                    elapsed_ms=sum(int(w[op + '_nanos']) for w in windows) / 1e6,
                    first_window_entries=int(windows[0][op + '_entries']), last_window_entries=int(windows[-1][op + '_entries']),
                    first_window_ms=int(windows[0][op + '_nanos']) / 1e6, last_window_ms=int(windows[-1][op + '_nanos']) / 1e6))
    if kind == 'timing':
        late = [r for r in rows if r['fork'] == fork.name and r['phase'] == 'measurement']
        forks.append(dict(pair=index, variant=variant, **{key: statistics.median(r[key] for r in late)
                                                        for key in ['elapsed_ms', 'us_per_event', 'bytes_per_event']}))
assert len({r['checksum'] for r in rows}) == 1
pairs = []
for pair in range(3):
    group = {r['variant']: r for r in forks if r['pair'] == pair}
    pairs.append(dict(pair=pair, before=group['before'], after=group['after'],
                      time_reduction_percent=100 * (1 - group['after']['elapsed_ms'] / group['before']['elapsed_ms']),
                      allocation_reduction_percent=100 * (1 - group['after']['bytes_per_event'] / group['before']['bytes_per_event'])))
medians = {v: {k: statistics.median(r[k] for r in forks if r['variant'] == v)
               for k in ['elapsed_ms', 'us_per_event', 'bytes_per_event']} for v in ['before', 'after']}
verified = 0
for variant in ['before', 'after']:
    root = out / variant
    for relative, expected in json.loads((root / 'sha256.json').read_text()).items():
        assert hashlib.sha256((root / relative).read_bytes()).hexdigest() == expected, relative
        verified += 1
for name, data in [('summary.csv', rows), ('forks.csv', forks), ('probe-summary.csv', probe_summaries),
                   ('windows-and-tails.csv', windows_and_tails)]:
    if not data:
        continue  # Timing-only experiments deliberately have no transaction probes.
    with (out / (prefix + name)).open('w', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(data[0])); writer.writeheader(); writer.writerows(data)
result = dict(series=series, pairs=pairs, medians_of_fork_medians=medians, verified_manifest_entries=verified,
              verified_authority_files=len(rows), checksum=rows[0]['checksum'],
              window_and_tail_medians={v: {k: statistics.median(r[k] for r in windows_and_tails if r['variant'] == v)
                  for k in windows_and_tails[0] if k not in ['fork', 'variant', 'repeat']} for v in ['before', 'after']})
(out / (prefix + 'comparison.json')).write_text(json.dumps(result, indent=2)); print(json.dumps(result, indent=2))
