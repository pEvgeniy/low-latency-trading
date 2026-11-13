"""Validate fixed-prehistory runs, fit history slopes and separately summarize observer/GC evidence."""
import csv
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import statistics as stats
import sys

out = Path(sys.argv[1]); rows = []; stages = []; authorities = {}; gc_rows = []
exclusions = json.loads((out / 'exclusions.json').read_text()) if (out / 'exclusions.json').exists() else {}
groups = ['Risk', 'Gateway', 'GatewayStatus', 'MatchingOther', 'MatchingCopy', 'OwnOrderTracker', 'TrackerCopy',
          'Accounting', 'StrategyLedgerCopy', 'StrategyOther', 'Snapshot', 'JournalFork', 'JournalAppend', 'Invariants', 'Delivery']
for fork in sorted((out / 'raw').iterdir()):
    assert json.loads((fork / 'exit.json').read_text())['exit_code'] == 0, fork
    kind, index = fork.name.split('-'); index = int(index)
    data = list(csv.DictReader((fork / 'summary.csv').open()))
    assert len([r for r in data if r['kind'] == 'cycle']) == 21
    for r in data:
        row = dict(fork=fork.name, mode=kind, **r)
        for k in ['history', 'repeat', 'operations', 'elapsed_nanos', 'cpu_nanos', 'allocated_bytes', 'gc_count', 'gc_millis']: row[k] = int(row[k])
        assert row['elapsed_nanos'] > 0 and row['allocated_bytes'] >= 0
        rows.append(row)
    for r in csv.DictReader((fork / 'stages.csv').open()):
        row = dict(fork=fork.name, **r)
        for k in ['history', 'repeat', 'group', 'calls', 'inclusive_nanos', 'exclusive_nanos', 'inclusive_bytes', 'exclusive_bytes']: row[k] = int(row[k])
        assert row['exclusive_nanos'] >= 0 and row['exclusive_bytes'] >= 0
        if fork.name not in exclusions: stages.append(row)
    for r in csv.DictReader((fork / 'sizes.csv').open()):
        n = int(r['history']) + (r['boundary'] == 'after')
        expected = {'own_orders': n, 'request_roots': n, 'bindings': n, 'reservations': n, 'gateway_decisions': n,
                    'ledger_fills': n, 'awaiting_markout': n, 'native_reports': 2*n, 'received_reports': 2*n,
                    'journal_entries': 3*n, 'pending_reports': 0, 'matching_used_ids': n+2, 'matching_requests': n+2, 'active_orders': 2}
        assert int(r['size']) == expected[r['collection']], r
    for p in fork.glob('h*.bin'):
        h = int(re.match(r'h(\d+)', p.name)[1]); digest = hashlib.sha256(p.read_bytes()).hexdigest()
        assert digest == p.with_suffix('.sha256').read_text()
        assert h not in authorities or authorities[h] == digest
        authorities[h] = digest
    assert len(list(fork.glob('h*.bin'))) == 21


def median_of_forks(data, key):
    return stats.median(stats.median(r[key] / r['operations'] for r in data if r['fork'] == f)
                        for f in {r['fork'] for r in data})


def write(name, data):
    if not data: return
    with (out / name).open('w', newline='') as f:
        w = csv.DictWriter(f, fieldnames=list(data[0])); w.writeheader(); w.writerows(data)


summary = []; controls = []; stage_groups = []; methods = []
for h in sorted(authorities):
    selected = [r for r in rows if r['mode'] == 'timing' and r['kind'] == 'cycle' and r['history'] == h]
    assert len(selected) == 9
    summary.append(dict(history=h, samples=len(selected), ns_per_cycle=median_of_forks(selected, 'elapsed_nanos'),
                        bytes_per_cycle=median_of_forks(selected, 'allocated_bytes'),
                        cpu_ns_per_cycle=median_of_forks(selected, 'cpu_nanos'),
                        min_ns=min(r['elapsed_nanos'] for r in selected), max_ns=max(r['elapsed_nanos'] for r in selected),
                        gc_overlapping_count_samples=sum(r['gc_count'] > 0 for r in selected), checksum=authorities[h]))
    for control in ['scalar', 'gateway_status', 'risk_snapshot']:
        selected = [r for r in rows if r['mode'] == 'timing' and r['kind'] == control and r['history'] == h+1]
        controls.append(dict(history=h+1, kind=control, ns_per_query=median_of_forks(selected, 'elapsed_nanos'),
                             bytes_per_query=median_of_forks(selected, 'allocated_bytes')))
    for group, name in enumerate(groups):
        values = []
        for repeat in range(3):
            selected = [r for r in stages if r['kind'] == 'cycle' and r['history'] == h and r['repeat'] == repeat and r['group'] == group]
            values.append({k: sum(r[k] for r in selected) for k in ['calls', 'exclusive_nanos', 'exclusive_bytes']})
        stage_groups.append(dict(history=h, group=name, **{k: stats.median(v[k] for v in values) for k in values[0]}))
    for method in sorted({r['method'] for r in stages if r['kind'] == 'cycle' and r['history'] == h}):
        selected = [r for r in stages if r['kind'] == 'cycle' and r['history'] == h and r['method'] == method]
        methods.append(dict(history=h, method=method, **{k: stats.median(r[k] for r in selected)
                            for k in ['calls', 'inclusive_nanos', 'exclusive_nanos', 'inclusive_bytes', 'exclusive_bytes']}))


def fit(key):
    xs = [r['history'] for r in summary]; ys = [r[key] for r in summary]
    mx, my = stats.mean(xs), stats.mean(ys)
    slope = sum((x-mx)*(y-my) for x, y in zip(xs, ys)) / sum((x-mx)**2 for x in xs)
    intercept = my-slope*mx
    residual = sum((y-intercept-slope*x)**2 for x, y in zip(xs, ys))
    total = sum((y-my)**2 for y in ys)
    return dict(slope_per_historical_order=slope, intercept=intercept, r_squared=1-residual/total)


def stamp(value): return datetime.fromisoformat(value.replace('Z', '+00:00')).timestamp()
def seconds(value):
    # JFR JSON duration is ISO-8601 seconds; fractional resolution is preserved to microseconds by timestamp parsing.
    assert value.startswith('PT') and value.endswith('S'), value
    return float(value[2:-1])


events = json.loads((out / 'raw/gc-0/events.json').read_text())['recording']['events']
pauses = []
for event in events:
    if event['type'] == 'jdk.GCPhasePause':
        v = event['values']; begin = stamp(v['startTime']); pauses.append((begin, begin+seconds(v['duration'])))
# Merge overlap to avoid counting nested/overlapping pause intervals twice.
merged = []
for begin, end in sorted(pauses):
    if merged and begin <= merged[-1][1]: merged[-1] = (merged[-1][0], max(end, merged[-1][1]))
    else: merged.append((begin, end))
growth = {r['history']: r for r in rows if r['mode'] == 'gc' and r['kind'] == 'gc_growth'}
for event in events:
    if event['type'] != 'org.hft.HistoryCycle' or event['values']['kind'] != 'gc_growth': continue
    v = event['values']; begin = stamp(v['startTime']); end = begin+seconds(v['duration'])
    overlap = sum(max(0, min(end, b)-max(begin, a)) for a, b in merged)
    row = growth[v['history']]
    gc_rows.append(dict(history=v['history'], elapsed_nanos=row['elapsed_nanos'], cpu_nanos=row['cpu_nanos'],
                        allocated_bytes=row['allocated_bytes'], pause_overlap_nanos=round(overlap*1e9)))
assert len(gc_rows) == 512 and len(growth) == 512
gc_groups = {}
for label, predicate in [('pause', lambda r: r['pause_overlap_nanos'] > 0), ('no_pause', lambda r: r['pause_overlap_nanos'] == 0)]:
    selected = [r for r in gc_rows if predicate(r)]
    gc_groups[label] = dict(samples=len(selected), median_ns=stats.median(r['elapsed_nanos'] for r in selected) if selected else None,
                             max_ns=max((r['elapsed_nanos'] for r in selected), default=None))

verified = 0
for base, manifest_name in [(out / 'baseline', 'sha256.json'), (out, 'agent-sha256.json'), (out, 'agent-v2-sha256.json')]:
    if not (base / manifest_name).exists(): continue
    for relative, expected in json.loads((base / manifest_name).read_text()).items():
        assert hashlib.sha256((base / relative).read_bytes()).hexdigest() == expected, relative
        verified += 1
result = dict(linear_fits={k: fit(k) for k in ['ns_per_cycle', 'bytes_per_cycle']},
              verified_manifest_entries=verified, verified_authority_files=sum(len(list(f.glob('h*.bin'))) for f in (out / 'raw').iterdir()),
              timing_cycles=63, fixed_cycles_all_modes=sum(r['kind'] == 'cycle' for r in rows),
              accepted_fixed_cycles=sum(r['kind'] == 'cycle' and r['fork'] not in exclusions for r in rows), gc_growth=gc_groups,
              gc_growth_allocated_bytes=sum(r['allocated_bytes'] for r in gc_rows),
              gc_growth_elapsed_nanos=sum(r['elapsed_nanos'] for r in gc_rows),
              gc_growth_pause_overlap_nanos=sum(r['pause_overlap_nanos'] for r in gc_rows),
              excluded_stage_pilots=exclusions, stage_groups=groups)
write('summary.csv', summary); write('controls.csv', controls); write('stage-groups.csv', stage_groups)
write('methods.csv', methods); write('all-measurements.csv', rows); write('gc-growth.csv', gc_rows)
(out / 'analysis.json').write_text(json.dumps(result, indent=2))
print(json.dumps(dict(analysis=result, summary=summary, controls=controls), indent=2))
