#!/usr/bin/env python3
"""Linux-only sequential suite. Run after schedulerLabClasses/tests, with Gradle stopped."""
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
SOURCE = ROOT / 'trading-orderbook/src/schedulerLab/java/org/hft/experiments/scheduler/SchedulerJitterLab.java'
CLASS = 'org.hft.experiments.scheduler.SchedulerJitterLab'
METRICS = ('p50', 'p99', 'p99.9', 'max')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path, help='New output directory, relative to project root')
    parser.add_argument('--cpu', type=int, default=2)
    parser.add_argument('--timeout-seconds', type=int, default=600)
    parser.add_argument('--resume', action='store_true', help='Reuse successful runs with matching source/CPU')
    parser.add_argument('--sudo-perf', action='store_true',
                        help='Read sudo password from stdin; elevate only perf, never save password')
    args = parser.parse_args()
    if sys.platform != 'linux' or args.cpu not in os.sched_getaffinity(0):
        parser.error('Linux and an allowed logical CPU are required')
    secret = None
    if args.sudo_perf:
        secret = sys.stdin.readline().rstrip('\r\n')
        if not secret:
            parser.error('sudo password missing on stdin')
        secret += '\n'
    output = ROOT / args.output
    if args.timeout_seconds <= 0:
        parser.error('timeout must be positive')
    if args.resume:
        metadata = json.loads((output / 'metadata.json').read_text())
        if (metadata['cpu'] != args.cpu or metadata['source_sha256'] != hashlib.sha256(SOURCE.read_bytes()).hexdigest()
                or metadata['allowed_cpus'] != sorted(os.sched_getaffinity(0))):
            parser.error('Resume source or CPU configuration mismatch')
        (output / 'resume.json').write_text(json.dumps({
            'utc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
            'timeout_seconds': args.timeout_seconds,
        }, indent=2) + '\n')
    else:
        output.mkdir(parents=True, exist_ok=False)
    raw = output / 'raw'
    raw.mkdir(exist_ok=args.resume)
    load = None

    def capture(name, command, stdin=None, reuse=False):
        if reuse and (raw / (name + '.exit')).exists() and (raw / (name + '.exit')).read_text().strip() == '0':
            return 0
        previous = list(raw.glob(name + '.*'))
        if previous:
            archive = output / 'incomplete' / (name + '-' + str(time.time_ns()))
            archive.mkdir(parents=True)
            for path in previous:
                path.rename(archive / path.name)
        (raw / (name + '.command.json')).write_text(json.dumps(command) + '\n')
        with (raw / (name + '.stdout')).open('w') as stdout, (raw / (name + '.stderr')).open('w') as stderr:
            try:
                result = subprocess.run(command, cwd=ROOT, text=True, input=stdin,
                                        stdout=stdout, stderr=stderr, timeout=args.timeout_seconds)
            except subprocess.TimeoutExpired:
                (raw / (name + '.timeout')).write_text(str(args.timeout_seconds) + '\n')
                (raw / (name + '.exit')).write_text('124\n')
                raise
        (raw / (name + '.exit')).write_text(str(result.returncode) + '\n')
        return result.returncode

    def stop_load():
        nonlocal load
        if load is not None:
            load.terminate()
            try:
                load.wait(timeout=5)
            except subprocess.TimeoutExpired:
                load.kill()
                load.wait()
            load = None

    def start_load():
        nonlocal load
        load = subprocess.Popen(['taskset', '-c', str(args.cpu), 'bash', '-c', 'while :; do :; done'],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1)
        if load.poll() is not None:
            raise RuntimeError('Contention worker failed')

    def interrupt(signum, frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupt)
    try:
        commands = {
            'kernel': ['uname', '-a'], 'cpu': ['lscpu'],
            'topology': ['lscpu', '-e=CPU,CORE,SOCKET,NODE,ONLINE'],
            'java': ['java', '-version'], 'perf-version': ['perf', '--version'],
            'processes': ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu'],
            'git-head': ['git', 'rev-parse', 'HEAD'], 'git-status': ['git', 'status', '--short'],
        }
        if not args.resume:
            for name, command in commands.items():
                capture(name, command)
        metadata = {
            'started_utc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
            'cpu': args.cpu, 'allowed_cpus': sorted(os.sched_getaffinity(0)),
            'siblings': Path(f'/sys/devices/system/cpu/cpu{args.cpu}/topology/thread_siblings_list').read_text().strip(),
            'perf_event_paranoid': Path('/proc/sys/kernel/perf_event_paranoid').read_text().strip(),
            'source_sha256': hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
            'period_ns': 100_000, 'warmup': 10_000, 'samples': 50_000,
            'perf_elevated': args.sudo_perf,
        }
        if not args.resume:
            (output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')
        java = ['java', '-Xms256m', '-Xmx256m', '-cp',
                'trading-orderbook/build/classes/java/schedulerLab', CLASS]
        rows = []
        configs = [('spin', False, False), ('park', False, False),
                   ('spin', True, False), ('park', True, False), ('spin', True, True)]
        # Block order fixed and recorded; each repetition starts a fresh JVM.
        for mode, affinity, contention in configs:
            label = f'{mode}-affinity{int(affinity)}-contention{int(contention)}'
            if contention:
                start_load()
            try:
                for repetition in range(1, 6):
                    name = f'{label}-{repetition}'
                    command = (['taskset', '-c', str(args.cpu)] if affinity else []) + java + [mode]
                    print(name, flush=True)
                    if capture(name, command, reuse=True):
                        raise RuntimeError(f'{name} failed; inspect raw logs')
                    values = dict(re.findall(r'^(p50|p99|p99\.9|max) ns: (\d+)$',
                                             (raw / (name + '.stdout')).read_text(), re.M))
                    if set(values) != set(METRICS):
                        raise RuntimeError(f'Malformed output: {name}')
                    values = {key: int(value) for key, value in values.items()}
                    if list(values.values()) != sorted(values.values()):
                        raise RuntimeError(f'Invalid percentile ordering: {name}')
                    rows.append(dict(mode=mode, affinity=affinity, contention=contention,
                                     repetition=repetition, **values))
            finally:
                stop_load()
        with (output / 'runs.csv').open('w', newline='') as stream:
            writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)
        summaries = []
        for mode, affinity, contention in configs:
            group = [r for r in rows if (r['mode'], r['affinity'], r['contention']) == (mode, affinity, contention)]
            summaries.append(dict(mode=mode, affinity=affinity, contention=contention,
                                  **{key: statistics.median(r[key] for r in group) for key in METRICS}))
        (output / 'summary.json').write_text(json.dumps(summaries, indent=2) + '\n')
        for contention in (False, True):
            if contention:
                start_load()
            try:
                name = f'perf-contention{int(contention)}'
                command = ['perf', 'stat', '-e', 'context-switches,cpu-migrations,task-clock',
                           '--', 'taskset', '-c', str(args.cpu)] + java + ['spin']
                if args.sudo_perf:
                    # Keep the JVM under the ordinary user; only the perf collector is root.
                    boundary = command.index('--') + 1
                    command[boundary:boundary] = ['runuser', '-u', pwd.getpwuid(os.getuid()).pw_name, '--']
                    # Secret is sent by pipe, absent from argv/logs.
                    command = ['sudo', '-S', '-p', '', '--'] + command
                code = capture(name, command, stdin=secret, reuse=True)
                print(f'{name}: exit {code}', flush=True)
            finally:
                stop_load()
        print(json.dumps(summaries, indent=2), flush=True)
    finally:
        stop_load()


if __name__ == '__main__':
    main()
