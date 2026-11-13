"""One isolated warmed fork per call; probes separated from unprobed timings."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[4]


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--variant', choices=['before', 'after'], required=True)
    p.add_argument('--kind', choices=['probe', 'timing'], required=True)
    p.add_argument('--fork', type=int, default=0)
    p.add_argument('--series', choices=['scheduled', 'unpaced'], default='scheduled')
    args = p.parse_args(); out = args.output.resolve()
    fork = out / ('raw' if args.series == 'scheduled' else 'raw-unpaced') / f'{args.kind}-{args.fork}-{args.variant}'
    fork.mkdir(parents=True, exist_ok=False)
    java = (ROOT / 'trading-system/build/performance-java.txt').read_text().strip()
    command = [java, '-Xms256m', '-Xmx768m', '--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED',
               '-Dllt.windowEvents=256', '-Dllt.prewarmRounds=5', '-Dllt.measurementRepeats=3',
               '-Dllt.transactionDiagnostics=' + str(args.kind == 'probe').lower(),
               '-cp', (out / args.variant / 'classpath.txt').read_text(), 'org.hft.simulation.WarmupComparisonMain',
               'DIRECT', 'W2', 'CAPACITY', '10000' if args.series == 'scheduled' else '0', '2048', '256', '1024', '2402', 'true', str(fork), 'FIFO']
    (fork / 'command.json').write_text(json.dumps(command, indent=2))
    with (fork / 'stdout.log').open('w') as log:
        result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, timeout=150)
    (fork / 'exit.json').write_text(json.dumps({'exit_code': result.returncode}))
    assert result.returncode == 0, fork
    rows = list(csv.DictReader((fork / 'sequence.csv').open()))
    assert len(rows) == 8 and len({r['checksum'] for r in rows}) == 1
    for row in rows:
        phase = fork / (row['phase'] + '-' + row['index'])
        properties = dict(line.split('=', 1) for line in (phase / 'summary.properties').read_text().splitlines()
                          if line and not line.startswith('#') and '=' in line)
        assert properties['correctness'] == 'PASS'
        assert properties['ordersSent'] == properties['ordersCompleted'] == properties['fills'] == '2048'
        assert properties['outstanding'] == properties['gatewayQueuedAtEnd'] == properties['rejected'] == properties['notSent'] == properties['droppedExternal'] == '0'
        assert hashlib.sha256((phase / 'verified-authority.bin').read_bytes()).hexdigest() == row['checksum']
        if args.kind == 'probe':
            with (phase / 'transactions.csv').open() as f:
                windows = list(csv.DictReader(f))
            for operation in ['copy', 'calculate', 'commit']:
                expected = 0 if operation == 'copy' else 6144
                assert sum(int(w[operation + '_calls']) for w in windows) == expected, operation
            assert sum(int(w['calculate_entries']) for w in windows) == 10_240
            assert sum(int(w['copy_entries']) for w in windows) == 0
            assert sum(int(w['commit_entries']) for w in windows) == 0
        else:
            assert not (phase / 'transactions.csv').exists()
    print(json.dumps(dict(fork=fork.name, phases=len(rows), status='PASS', checksum=rows[0]['checksum'])), flush=True)


if __name__ == '__main__':
    main()
