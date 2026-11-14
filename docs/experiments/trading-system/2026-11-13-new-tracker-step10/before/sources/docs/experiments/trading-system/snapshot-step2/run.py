"""Bounded W2/DIRECT experiment; freeze compiled variants before paired runs."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[4]


def props(path):
    return dict(line.split('=', 1) for line in path.read_text().splitlines()
                if line and not line.startswith('#') and '=' in line)


def capture(out, label):
    variant = out / label
    variant.mkdir(parents=True, exist_ok=False)
    cp = (ROOT / 'trading-system/build/performance-classpath.txt').read_text().strip().split(';')
    frozen = []
    for i, entry in enumerate(cp):
        p = Path(entry)
        if p.is_dir():
            target = variant / 'classpath' / str(i)
            shutil.copytree(p, target)
            frozen.append(str(target))
        else:
            frozen.append(entry)
    (variant / 'classpath.txt').write_text(';'.join(frozen))
    sources = list((ROOT / 'trading-system/src').rglob('*.java'))
    sources += [ROOT / 'trading-system/build.gradle.kts', Path(__file__)]
    manifest = {}
    for source in sources:
        relative = source.relative_to(ROOT)
        dest = variant / 'sources' / relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)
    for p in variant.rglob('*'):
        if p.is_file():
            manifest[p.relative_to(variant).as_posix()] = hashlib.sha256(p.read_bytes()).hexdigest()
    (variant / 'sha256.json').write_text(json.dumps(manifest, indent=2))


def trial(out, label, name, rate, profile=False):
    run = out / 'raw' / name
    run.mkdir(parents=True, exist_ok=False)
    java = (ROOT / 'trading-system/build/performance-java.txt').read_text().strip()
    command = [java, '-Xms256m', '-Xmx768m', '--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED']
    if profile:
        command += ['-XX:FlightRecorderOptions=stackdepth=128',
                    f'-XX:StartFlightRecording=filename={run / "profile.jfr"},settings=profile,dumponexit=true']
    command += ['-cp', (out / label / 'classpath.txt').read_text(),
                'org.hft.simulation.TradingBenchmarkMain', 'DIRECT', 'W2', 'CAPACITY',
                str(rate), '2048', '256', '1024', '2402', 'true', str(run), 'FIFO']
    (run / 'command.json').write_text(json.dumps(command, indent=2))
    with (run / 'stdout.log').open('w') as log:
        result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, timeout=90)
    (run / 'exit.json').write_text(json.dumps({'exit_code': result.returncode}))
    if result.returncode:
        raise RuntimeError(f'Failed: {run}')
    p = props(run / 'summary.properties')
    assert p['correctness'] == 'PASS' and p['telemetry'] == 'scalar'
    assert p['ordersSent'] == p['ordersCompleted'] == p['fills'] == '2048'
    assert p['outstanding'] == p['gatewayQueuedAtEnd'] == p['rejected'] == p['notSent'] == p['droppedExternal'] == '0'
    assert hashlib.sha256((run / 'verified-authority.bin').read_bytes()).hexdigest() == p['checksum']
    row = dict(name=name, variant=label, rate=rate, checksum=p['checksum'],
               bytes_per_event=int(p['tradingOwnerAllocatedBytes']) / 2048,
               elapsed_ms=int(p['elapsedNanos']) / 1e6, gc_count=int(p['gcCount']))
    with (run / 'latencies.csv').open() as f:
        for metric in csv.DictReader(f):
            if metric['metric'] in ['ingress', 'fullCycle', 'scheduledFullCycle']:
                row[metric['metric'] + '_p99_ms'] = float(metric['p99_us']) / 1000
    print(json.dumps(row), flush=True)
    return row


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['capture', 'profile', 'compare'])
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--variant', default='before')
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if args.action == 'capture':
        capture(out, args.variant)
    elif args.action == 'profile':
        trial(out, args.variant, 'profile-' + args.variant, 0, True)
    else:
        rows = []
        for rate in [0, 10000]:
            for pair in range(3):
                order = ['before', 'after'] if pair % 2 == 0 else ['after', 'before']
                for label in order:
                    row = trial(out, label, f'rate-{rate}-pair-{pair}-{label}', rate)
                    row['pair'] = pair
                    rows.append(row)
        assert len({r['checksum'] for r in rows}) == 1
        with (out / 'summary.csv').open('w', newline='') as f:
            writer = csv.DictWriter(f, fieldnames=list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)


if __name__ == '__main__':
    main()
