#!/usr/bin/env python3
"""Sequential guest-CPU experiments; perf/strace are separate diagnostics."""
import argparse
import csv
import hashlib
import json
import os
import pwd
from pathlib import Path
import re
import signal
import statistics
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
CP = 'trading-orderbook/build/classes/java/schedulerLab'
SCHEDULER = 'org.hft.experiments.scheduler.SchedulerJitterLab'
NOISE = 'org.hft.experiments.kernel.KernelNoiseLab'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    parser.add_argument('--main-cpu', type=int, default=2)
    parser.add_argument('--other-cpu', type=int, default=0)
    parser.add_argument('--sudo-perf', action='store_true')
    parser.add_argument('--diagnostics-only', action='store_true')
    args = parser.parse_args()
    if sys.platform != 'linux':
        parser.error('Linux required')
    allowed = sorted(os.sched_getaffinity(0))
    if args.main_cpu == args.other_cpu or not {args.main_cpu, args.other_cpu} <= set(allowed):
        parser.error('Two distinct allowed CPUs required')
    password = sys.stdin.readline().rstrip('\r\n') if args.sudo_perf else None
    output = ROOT / args.output
    output.mkdir(parents=True, exist_ok=False)
    raw = output / 'raw'
    raw.mkdir()
    os.environ['LC_ALL'] = 'C'
    java = ['java', '-Xms256m', '-Xmx256m', '-cp', CP]
    scheduler = ['taskset', '-c', str(args.main_cpu)] + java + [SCHEDULER, 'spin']

    def save(name, value):
        (output / name).write_text(json.dumps(value, indent=2) + '\n')

    def capture(name, command, timeout=120, stdin=None):
        (raw / (name + '.command.json')).write_text(json.dumps(command) + '\n')
        with (raw / (name + '.stdout')).open('w') as stdout, (raw / (name + '.stderr')).open('w') as stderr:
            started = time.monotonic()
            try:
                result = subprocess.run(command, cwd=ROOT, stdout=stdout, stderr=stderr,
                                        input=stdin, text=True, timeout=timeout)
            except subprocess.TimeoutExpired:
                (raw / (name + '.exit')).write_text('124\n')
                raise
        (raw / (name + '.exit')).write_text(str(result.returncode) + '\n')
        (raw / (name + '.elapsed-seconds')).write_text(f'{time.monotonic() - started:.9f}\n')
        return result.returncode

    paths = [Path(__file__), ROOT / 'trading-orderbook/src/schedulerLab/java/org/hft/experiments/kernel/KernelNoiseLab.java',
             ROOT / 'trading-orderbook/src/schedulerLab/java/org/hft/experiments/scheduler/SchedulerJitterLab.java',
             *[ROOT / CP / (c.replace('.', '/') + '.class') for c in (SCHEDULER, NOISE)]]
    save('metadata.json', dict(started_utc=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                              main_cpu=args.main_cpu, other_cpu=args.other_cpu, allowed=allowed,
                              repetitions=5, competitor_settle_seconds=2,
                              diagnostics_only=args.diagnostics_only,
                              hashes={str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in paths}))
    for name, command in {'kernel': ['uname', '-a'], 'cpu': ['lscpu'], 'java': ['java', '-version'],
                          'git-head': ['git', 'rev-parse', 'HEAD'], 'git-status': ['git', 'status', '--short'],
                          'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu']}.items():
        if capture(name, command):
            raise RuntimeError('Metadata failed: ' + name)

    def snapshots(name):
        for item in ('interrupts', 'softirqs'):
            (raw / (name + '.' + item)).write_text(Path('/proc/' + item).read_text())

    def stop(signum, frame):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, stop)

    configs = [('baseline', None, None), ('compute-same', 'compute', args.main_cpu),
               ('syscall-same', 'syscall', args.main_cpu), ('syscall-other', 'syscall', args.other_cpu)]

    def run_case(name, mode, cpu, diagnostic=False):
        worker = None
        print(name, flush=True)
        with (raw / (name + '-load.stdout')).open('w') as loadout, (raw / (name + '-load.stderr')).open('w') as loaderr:
            try:
                if mode:
                    command = ['taskset', '-c', str(cpu)] + java + [NOISE, mode, '300']
                    (raw / (name + '-load.command.json')).write_text(json.dumps(command) + '\n')
                    worker = subprocess.Popen(command, cwd=ROOT, stdout=loadout, stderr=loaderr)
                    deadline = time.monotonic() + 30
                    while 'ready:' not in (raw / (name + '-load.stdout')).read_text():
                        if worker.poll() is not None or time.monotonic() > deadline:
                            raise RuntimeError('Competitor not ready')
                        time.sleep(.05)
                    time.sleep(2)  # settling, not proof of JIT steady state
                    masks = {p.parent.name: p.read_text().split('Cpus_allowed_list:')[1].splitlines()[0].strip()
                             for p in Path(f'/proc/{worker.pid}/task').glob('*/status')}
                    (raw / (name + '-load.affinity.json')).write_text(json.dumps(masks, indent=2) + '\n')
                    if not masks or set(masks.values()) != {str(cpu)}:
                        raise RuntimeError('Unexpected competitor affinity')
                snapshots(name + '-before')
                command = scheduler
                stdin = None
                if diagnostic:
                    command = ['perf', 'stat', '-x', ';', '-o', str(raw / (name + '.perf')),
                               '-e', 'task-clock,context-switches,cpu-migrations', '--']
                    if args.sudo_perf:
                        command = ['sudo', '-S', '-p', ''] + command + ['runuser', '-u', pwd.getpwuid(os.getuid()).pw_name, '--']
                        stdin = password + '\n'
                    command = command + scheduler
                status = capture(name, command, stdin=stdin)
                snapshots(name + '-after')
                if worker is not None and worker.poll() is not None:
                    raise RuntimeError('Competitor ended before benchmark')
                if status:
                    if diagnostic:
                        return None  # preserve denied/unavailable perf as evidence
                    raise RuntimeError(name + ' failed')
                text = (raw / (name + '.stdout')).read_text()
                values = {key: int(re.search(re.escape(key) + r' ns: (\d+)', text).group(1))
                          for key in ('p50', 'p99', 'p99.9', 'max')}
                if list(values.values()) != sorted(values.values()):
                    raise RuntimeError('Invalid percentiles')
                return values
            finally:
                if worker is not None:
                    worker.terminate()
                    try:
                        worker.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        worker.kill()
                        worker.wait()
                    (raw / (name + '-load.exit')).write_text(str(worker.returncode) + '\n')

    rows = []
    for repetition in ([] if args.diagnostics_only else range(1, 6)):
        order = configs[repetition % 4:] + configs[:repetition % 4]
        if repetition % 2 == 0:
            order = list(reversed(order))
        for label, mode, cpu in order:
            values = run_case(f'{repetition}-{label}', mode, cpu)
            rows.append(dict(order=len(rows) + 1, repetition=repetition, scenario=label, **values))
            with (output / 'runs.csv').open('w', newline='') as stream:
                writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
                writer.writeheader()
                writer.writerows(rows)
            time.sleep(1)
    summary = {}
    if rows:
        summary = {label: {key + '_us': statistics.median(r[key] for r in rows if r['scenario'] == label) / 1000
                           for key in ('p50', 'p99', 'p99.9', 'max')} for label, _, _ in configs}
        save('summary.json', summary)
    for label, mode, cpu in configs:
        run_case('perf-' + label, mode, cpu, diagnostic=True)
        time.sleep(1)
    if not args.diagnostics_only:
        capture('strace', ['strace', '-f', '-c', '-e', 'trace=write', '-o', str(raw / 'strace.summary')]
                + java + [NOISE, 'syscall', '2'])
    deltas = {}
    for before in raw.glob('*-before.softirqs'):
        after = Path(str(before).replace('-before.softirqs', '-after.softirqs'))
        def parse(path):
            return {line.split(':')[0].strip(): list(map(int, line.split(':')[1].split()))
                    for line in path.read_text().splitlines()[1:] if ':' in line}
        a, b = parse(before), parse(after)
        deltas[before.stem] = {key: [y - x for x, y in zip(a[key], b[key])] for key in a}
    save('softirq-deltas.json', deltas)
    capture('processes-after', ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu'])
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == '__main__':
    main()
