"""CPU and allocation evidence restricted to owner and late measured phases."""
from collections import Counter
from datetime import datetime
import csv
import hashlib
import json
from pathlib import Path
import re
import statistics
import sys


def time(s):
    return datetime.fromisoformat(s.replace('Z', '+00:00')).timestamp()


def seconds(s):
    match = re.fullmatch(r'PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?', s)
    return sum(float(value or 0) * scale for value, scale in zip(match.groups(), [3600, 60, 1]))


def name(method):
    return method['type']['name'] + '.' + method['name']


def category(methods):
    targets = {
        'org/hft/orders/OrderLifecycleTracker$PreparedReport.orders': 'accounting.preview',
        'org/hft/risk/PreTradeRiskManager.calculate': 'risk.calculate',
        'org/hft/risk/PreTradeRiskManager.incrementalReportAccounting': 'risk.report.delta',
        'org/hft/risk/PreTradeRiskManager.prepareReportAccounting': 'risk.report.delta',
        'org/hft/risk/PreTradeRiskManager.commitReportAccounting': 'risk.report.publish',
        'org/hft/orders/OrderLifecycleTracker.copy': 'tracker.copy',
        'org/hft/risk/PreTradeRiskManager.snapshot': 'risk.snapshot',
        'org/hft/risk/PreTradeRiskManager.commit': 'risk.commit',
        'org/hft/strategy/StrategyLedger.copy': 'strategy.ledger.copy',
        'org/hft/matching/MatchingEngine$State.copy': 'matching.state.copy',
    }
    for method in methods:  # Innermost relevant frame: groups do not double count.
        if method in targets:
            return targets[method]
    return 'other'


def analyze(fork):
    events = json.loads((fork / 'events.json').read_text())['recording']['events']
    markers = [e['values'] for e in events if e['type'] == 'org.hft.BenchmarkMeasurement']
    assert len(markers) == 8
    phases = []
    cpu_categories, cpu_leaf, cpu_lines = Counter(), Counter(), Counter()
    allocation_categories, allocation_lines, allocation_classes = Counter(), Counter(), Counter()
    samples = allocations = weights = blocks = deopts = 0
    folded = Counter()
    snapshot_cpu_callers, snapshot_allocation_callers = Counter(), Counter()
    for phase in sorted(markers, key=lambda p: time(p['startTime'])):
        if not phase['run'].startswith('measurement'):
            continue
        start = time(phase['startTime']); end = start + seconds(phase['duration'])
        owner = phase['eventThread']['javaThreadId']
        phase_samples = phase_weight = 0
        for event in events:
            value = event['values']
            if not start <= time(value['startTime']) <= end:
                continue
            kind = event['type']
            if kind in ['jdk.JavaMonitorEnter', 'jdk.ThreadPark', 'jdk.Deoptimization']:
                if (value.get('eventThread') or {}).get('javaThreadId') == owner:
                    if kind == 'jdk.Deoptimization': deopts += 1
                    else: blocks += 1
            if kind not in ['jdk.ExecutionSample', 'jdk.NativeMethodSample', 'jdk.ObjectAllocationSample']:
                continue
            thread = value.get('sampledThread') if kind != 'jdk.ObjectAllocationSample' else value.get('eventThread')
            if (thread or {}).get('javaThreadId') != owner:
                continue
            frames = (value.get('stackTrace') or {}).get('frames', [])
            methods = [name(f['method']) for f in frames]
            first = next((f for f in frames if f['method']['type']['name'].startswith('org/hft/')), None)
            line = name(first['method']) + ':' + str(first['lineNumber']) if first else 'no-business-frame'
            snapshot_caller = None
            target = 'org/hft/risk/PreTradeRiskManager.snapshot'
            if target in methods:
                index = methods.index(target) + 1
                snapshot_caller = methods[index] if index < len(methods) else 'truncated'
            if kind == 'jdk.ObjectAllocationSample':
                weight = value['weight']; weights += weight; phase_weight += weight; allocations += 1
                allocation_categories[category(methods)] += weight
                allocation_lines[line] += weight
                allocation_classes[value['objectClass']['name']] += weight
                if snapshot_caller: snapshot_allocation_callers[snapshot_caller] += weight
            elif methods:
                samples += 1; phase_samples += 1
                cpu_categories[category(methods)] += 1; cpu_leaf[methods[0]] += 1; cpu_lines[line] += 1
                folded[';'.join(reversed(methods))] += 1
                if snapshot_caller: snapshot_cpu_callers[snapshot_caller] += 1
        properties = dict(line.split('=', 1) for line in (fork / phase['run'] / 'summary.properties').read_text().splitlines()
                          if line and not line.startswith('#') and '=' in line)
        with (fork / phase['run'] / 'windows.csv').open() as f:
            windows = list(csv.DictReader(f))
        phases.append(dict(run=phase['run'], wall_ms=phase['measuredElapsedNanos'] / 1e6,
                           cpu_ms=phase['ownerCpuNanos'] / 1e6, cpu_fraction=phase['ownerCpuNanos'] / phase['measuredElapsedNanos'],
                           owner_exact_allocated_bytes=int(properties['tradingOwnerAllocatedBytes']),
                           gc_reported_ms=int(properties['gcCollectionMillis']),
                           compilation_ms=sum(int(w['compilation_millis']) for w in windows),
                           cpu_samples=phase_samples, allocation_sample_weight=phase_weight))
    result = dict(phases=phases, owner_cpu_samples=samples, owner_allocation_samples=allocations,
                  allocation_sample_weight=weights, cpu_categories=cpu_categories.most_common(), cpu_leaf=cpu_leaf.most_common(12),
                  cpu_business_lines=cpu_lines.most_common(12), allocation_categories=allocation_categories.most_common(),
                  allocation_business_lines=allocation_lines.most_common(15), allocation_classes=allocation_classes.most_common(12),
                  recorded_owner_blocking_events=blocks, recorded_owner_deoptimizations=deopts,
                  snapshot_cpu_callers=snapshot_cpu_callers.most_common(), snapshot_allocation_callers=snapshot_allocation_callers.most_common(),
                  caveat='Late measured owner intervals only; CPU counts and allocation weights are sampling estimates, not exact per-method time/bytes.')
    (fork / 'focused-analysis.json').write_text(json.dumps(result, indent=2))
    (fork / 'cpu.folded').write_text('\n'.join(stack + ' ' + str(count) for stack, count in folded.items()) + '\n')
    return result


def main():
    out = Path(sys.argv[1]); results = []; rows = []; verified = 0
    for fork in sorted((out / 'raw').iterdir()):
        assert json.loads((fork / 'exit.json').read_text())['exit_code'] == 0
        if (fork / 'events.json').exists():
            result = analyze(fork); results.append(dict(fork=fork.name, **result))
        for phase in csv.DictReader((fork / 'sequence.csv').open()):
            path = fork / (phase['phase'] + '-' + phase['index'])
            properties = dict(line.split('=', 1) for line in (path / 'summary.properties').read_text().splitlines()
                              if line and not line.startswith('#') and '=' in line)
            assert properties['correctness'] == 'PASS'
            assert properties['ordersSent'] == properties['ordersCompleted'] == properties['fills'] == '2048'
            assert properties['outstanding'] == properties['gatewayQueuedAtEnd'] == properties['rejected'] == properties['notSent'] == properties['droppedExternal'] == '0'
            assert hashlib.sha256((path / 'verified-authority.bin').read_bytes()).hexdigest() == properties['checksum']
            verified += 1
            cpu = dict(line.split('=', 1) for line in (path / 'owner-cpu.properties').read_text().splitlines())
            rows.append(dict(fork=fork.name, phase=phase['phase'], index=phase['index'], wall_ms=int(properties['elapsedNanos']) / 1e6,
                             us_per_event=int(properties['elapsedNanos']) / 2048e3, cpu_ms=int(cpu['ownerCpuNanos']) / 1e6,
                             bytes_per_event=int(properties['tradingOwnerAllocatedBytes']) / 2048, checksum=properties['checksum']))
    assert len({r['checksum'] for r in rows}) == 1
    manifest = json.loads((out / 'instrumented/sha256.json').read_text())
    for relative, expected in manifest.items():
        assert hashlib.sha256((out / 'instrumented' / relative).read_bytes()).hexdigest() == expected, relative
    with (out / 'summary.csv').open('w', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0])); writer.writeheader(); writer.writerows(rows)
    summary = dict(recordings=results, forks=[dict(fork=f, late_median_wall_ms=statistics.median(r['wall_ms'] for r in rows if r['fork'] == f and r['phase'] == 'measurement')) for f in sorted({r['fork'] for r in rows})],
                   verified_authority_files=verified, verified_manifest_entries=len(manifest), checksum=rows[0]['checksum'])
    (out / 'analysis.json').write_text(json.dumps(summary, indent=2))
    for result in results:
        print(json.dumps({k: result[k] for k in ['fork', 'owner_cpu_samples', 'cpu_categories', 'cpu_business_lines', 'allocation_sample_weight', 'allocation_categories', 'allocation_business_lines', 'recorded_owner_blocking_events', 'recorded_owner_deoptimizations']}))


if __name__ == '__main__':
    main()
