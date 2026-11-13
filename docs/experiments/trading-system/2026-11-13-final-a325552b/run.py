"""Final committed-source validation: longer paced traces plus separate capacity control."""
import argparse
import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[4]
OUT = Path(__file__).resolve().parent


def props(path):
    return dict(line.split('=', 1) for line in path.read_text().splitlines()
                if line and not line.startswith('#') and '=' in line)


def main():
    p = argparse.ArgumentParser()
    p.add_argument('action', choices=['capture', 'run'])
    p.add_argument('--series', choices=['scheduled', 'unpaced'], default='scheduled')
    p.add_argument('--fork', type=int, default=0)
    args = p.parse_args()
    java = Path((ROOT / 'trading-system/build/performance-java.txt').read_text().strip())
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    assert head.startswith('a325552b'), head
    subprocess.run(['git', 'diff', '--exit-code', head, '--', 'trading-system', 'trading-labs',
                    'memory-layout-lab', 'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties'], cwd=ROOT, check=True)
    if args.action == 'capture':
        sys.dont_write_bytecode = True
        spec = importlib.util.spec_from_file_location('freeze', ROOT / 'docs/experiments/trading-system/snapshot-step2/run.py')
        helper = importlib.util.module_from_spec(spec); spec.loader.exec_module(helper)
        helper.capture(OUT, 'committed')
        environment = dict(commit=head, platform=platform.platform(), python=platform.python_version(),
                           count=50000, local_warmup=256, prewarm_rounds=5, late_repeats=3,
                           window_events=1000, java=str(java), note='Runtime/build sources unchanged after the two commits.')
        (OUT / 'environment.json').write_text(json.dumps(environment, indent=2))
        with (OUT / 'java-version.txt').open('w') as f:
            subprocess.run([str(java), '-version'], stdout=f, stderr=subprocess.STDOUT, check=True, timeout=20)
        return
    fork = OUT / 'raw' / f'{args.series}-{args.fork}'
    fork.mkdir(parents=True, exist_ok=False)
    command = [str(java), '-Xms256m', '-Xmx768m', '--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED',
               '-Dllt.windowEvents=1000', '-Dllt.prewarmRounds=5', '-Dllt.measurementRepeats=3',
               '-Dllt.transactionDiagnostics=false', '-Dllt.jfrPhase=true',
               '-cp', (OUT / 'committed/classpath.txt').read_text(), 'org.hft.simulation.WarmupComparisonMain',
               'DIRECT', 'W2', 'CAPACITY', '10000' if args.series == 'scheduled' else '0',
               '50000', '256', '1024', '2402', 'true', str(fork), 'FIFO']
    (fork / 'command.json').write_text(json.dumps(command, indent=2))
    with (fork / 'stdout.log').open('w') as log:
        result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, timeout=600)
    (fork / 'exit.json').write_text(json.dumps(dict(exit_code=result.returncode)))
    assert result.returncode == 0, fork
    sequence = list(csv.DictReader((fork / 'sequence.csv').open()))
    assert len(sequence) == 8 and len({r['checksum'] for r in sequence}) == 1
    for row in sequence:
        directory = fork / (row['phase'] + '-' + row['index']); summary = props(directory / 'summary.properties')
        assert summary['correctness'] == 'PASS'
        assert summary['ordersSent'] == summary['ordersCompleted'] == summary['fills'] == '50000'
        assert summary['outstanding'] == summary['gatewayQueuedAtEnd'] == summary['rejected'] == summary['notSent'] == summary['droppedExternal'] == '0'
        assert hashlib.sha256((directory / 'verified-authority.bin').read_bytes()).hexdigest() == row['checksum']
        windows = list(csv.DictReader((directory / 'windows.csv').open()))
        assert len(windows) == 50 and int(windows[0]['from_inclusive']) == 0 and int(windows[-1]['to_exclusive']) == 50000
        assert sum(int(w['elapsed_nanos']) for w in windows) == int(summary['elapsedNanos'])
        assert sum(int(w['allocated_bytes']) for w in windows) == int(summary['tradingOwnerAllocatedBytes'])
        assert not (directory / 'transactions.csv').exists()
    print(json.dumps(dict(fork=fork.name, count=50000, traces=8, status='PASS', checksum=sequence[0]['checksum'])), flush=True)


if __name__ == '__main__':
    main()
