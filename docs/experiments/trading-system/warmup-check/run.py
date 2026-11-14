"""Three fresh JVM blocks: legacy control, instrumented cold, and 5 disposable prewarm rounds +3 repeats."""
import argparse
import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[4]


def props(path):
    return dict(line.split('=', 1) for line in path.read_text().splitlines()
                if line and not line.startswith('#') and '=' in line)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    out = args.output.resolve()
    spec = importlib.util.spec_from_file_location('freeze', ROOT / 'docs/experiments/trading-system/snapshot-step2/run.py')
    helper = importlib.util.module_from_spec(spec)
    sys.dont_write_bytecode = True
    spec.loader.exec_module(helper)
    helper.capture(out, 'instrumented')
    shutil.copyfile(__file__, out / 'runner.py')
    java = (ROOT / 'trading-system/build/performance-java.txt').read_text().strip()
    cp = (out / 'instrumented/classpath.txt').read_text()
    rows, window_rows = [], []
    orders = [['legacy', 'cold', 'warm'], ['warm', 'cold', 'legacy'], ['cold', 'legacy', 'warm']]
    for block, variants in enumerate(orders):
        for variant in variants:
            fork = out / 'raw' / f'block-{block}-{variant}'
            fork.mkdir(parents=True, exist_ok=False)
            prewarm = 5 if variant == 'warm' else 0
            repeats = 3 if variant == 'warm' else 1
            width = 0 if variant == 'legacy' else 256
            command = [java, '-Xms256m', '-Xmx768m', '--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED',
                       f'-Dllt.windowEvents={width}', f'-Dllt.prewarmRounds={prewarm}', f'-Dllt.measurementRepeats={repeats}',
                       '-cp', cp, 'org.hft.simulation.' + ('TradingBenchmarkMain' if variant == 'legacy' else 'WarmupComparisonMain'),
                       'DIRECT', 'W2', 'CAPACITY', '10000', '2048', '256', '1024', '2402', 'true', str(fork), 'FIFO']
            (fork / 'command.json').write_text(json.dumps(command, indent=2))
            with (fork / 'stdout.log').open('w') as log:
                result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, timeout=90)
            (fork / 'exit.json').write_text(json.dumps({'exit_code': result.returncode}))
            if result.returncode:
                raise RuntimeError(f'Invalid fork: {fork}')
            phases = [fork] if variant == 'legacy' else sorted(p for p in fork.iterdir() if p.is_dir())
            for phase in phases:
                p = props(phase / 'summary.properties')
                assert p['correctness'] == 'PASS' and p['telemetry'] == 'scalar'
                assert p['ordersSent'] == p['ordersCompleted'] == p['fills'] == '2048'
                assert p['outstanding'] == p['gatewayQueuedAtEnd'] == p['rejected'] == p['notSent'] == p['droppedExternal'] == '0'
                assert p['warmupFills'] == '256'
                assert hashlib.sha256((phase / 'verified-authority.bin').read_bytes()).hexdigest() == p['checksum']
                name = 'measurement-0' if variant == 'legacy' else phase.name
                row = dict(block=block, variant=variant, phase=name.split('-')[0], index=int(name.split('-')[1]),
                           checksum=p['checksum'], elapsed_ms=int(p['elapsedNanos']) / 1e6,
                           us_per_event=int(p['elapsedNanos']) / 2048e3,
                           bytes_per_event=int(p['tradingOwnerAllocatedBytes']) / 2048,
                           gc_count=int(p['gcCount']), gc_millis=int(p['gcCollectionMillis']), compilation_millis=-1)
                if width:
                    with (phase / 'windows.csv').open() as f:
                        windows = list(csv.DictReader(f))
                    assert len(windows) == 8
                    assert sum(int(w['elapsed_nanos']) for w in windows) == int(p['elapsedNanos'])
                    assert sum(int(w['allocated_bytes']) for w in windows) == int(p['tradingOwnerAllocatedBytes'])
                    row['compilation_millis'] = sum(int(w['compilation_millis']) for w in windows)
                    for w in windows:
                        count = int(w['to_exclusive']) - int(w['from_inclusive'])
                        window_rows.append(dict(block=block, variant=variant, phase=row['phase'], index=row['index'],
                                                **w, us_per_event=int(w['elapsed_nanos']) / count / 1000,
                                                bytes_per_event=int(w['allocated_bytes']) / count))
                rows.append(row)
            print(json.dumps([r for r in rows if r['block'] == block and r['variant'] == variant]), flush=True)
    assert len({r['checksum'] for r in rows}) == 1
    for name, data in [('summary.csv', rows), ('windows.csv', window_rows)]:
        with (out / name).open('w', newline='') as f:
            writer = csv.DictWriter(f, fieldnames=list(data[0]))
            writer.writeheader()
            writer.writerows(data)
    manifest = json.loads((out / 'instrumented/sha256.json').read_text())
    for name, expected in manifest.items():
        assert hashlib.sha256((out / 'instrumented' / name).read_bytes()).hexdigest() == expected, name
    (out / 'verification.json').write_text(json.dumps(dict(forks=9, trials=len(rows), manifest_entries=len(manifest),
                                                         checksum=rows[0]['checksum'], status='PASS'), indent=2))


if __name__ == '__main__':
    main()
