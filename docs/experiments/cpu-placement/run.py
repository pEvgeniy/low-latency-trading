#!/usr/bin/env python3
"""Sequential Linux placement experiment. Labels describe guest CPUs, not host cores."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import statistics
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / 'trading-orderbook/src/schedulerLab/java/org/hft/experiments/topology/TopologyComputeLab.java'
CLASS = 'org.hft.experiments.topology.TopologyComputeLab'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    parser.add_argument('--main-cpu', type=int, required=True)
    parser.add_argument('--other-cpu', type=int, required=True)
    args = parser.parse_args()
    if sys.platform != 'linux':
        parser.error('Linux required')
    allowed = sorted(os.sched_getaffinity(0))
    if args.main_cpu not in allowed or args.other_cpu not in allowed or args.main_cpu == args.other_cpu:
        parser.error('Two distinct allowed guest logical CPUs required')
    output = ROOT / args.output
    output.mkdir(parents=True, exist_ok=False)
    raw = output / 'raw'
    raw.mkdir()
    java = ['java', '-Xms256m', '-Xmx256m', '-cp',
            'trading-orderbook/build/classes/java/schedulerLab', CLASS]
    classfile = ROOT / 'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/topology/TopologyComputeLab.class'
    metadata = dict(started_utc=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                    main_cpu=args.main_cpu, other_cpu=args.other_cpu, allowed_cpus=allowed,
                    source_sha256=hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
                    class_sha256=hashlib.sha256(classfile.read_bytes()).hexdigest(),
                    runner_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                    warmup_seconds=2, measure_seconds=5, repetitions=5,
                    placement_scope='guest logical CPUs; physical SMT/P/E placement unverified')
    (output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')

    def capture(name, command, timeout=60):
        (raw / (name + '.command.json')).write_text(json.dumps(command) + '\n')
        with (raw / (name + '.stdout')).open('w') as stdout, (raw / (name + '.stderr')).open('w') as stderr:
            try:
                run = subprocess.run(command, cwd=ROOT, stdout=stdout, stderr=stderr, timeout=timeout)
            except subprocess.TimeoutExpired:
                (raw / (name + '.exit')).write_text('124\n')
                raise
        (raw / (name + '.exit')).write_text(str(run.returncode) + '\n')
        return run.returncode

    for name, command in {
        'kernel': ['uname', '-a'], 'cpu': ['lscpu'],
        'topology': ['lscpu', '-e=CPU,CORE,SOCKET,NODE,ONLINE'], 'caches': ['lscpu', '-C'],
        'java': ['java', '-version'], 'git-head': ['git', 'rev-parse', 'HEAD'],
        'git-status': ['git', 'status', '--short'],
        'processes': ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu'],
    }.items():
        if capture(name, command):
            raise RuntimeError(f'Metadata command failed: {name}')
    topology = {}
    for cpu in allowed:
        base = Path(f'/sys/devices/system/cpu/cpu{cpu}')
        paths = list((base / 'topology').glob('*'))
        paths += [p for p in (base / 'cache').glob('index*/*') if p.name in
                  ('level', 'type', 'size', 'shared_cpu_list')]
        topology[str(cpu)] = {str(p.relative_to(base)): p.read_text().strip()
                              for p in paths if p.is_file() and os.access(p, os.R_OK)}
    (output / 'sysfs.json').write_text(json.dumps(topology, indent=2) + '\n')

    def interrupt(signum, frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupt)
    configs = [('baseline', None), ('same-vcpu', args.main_cpu), ('other-vcpu', args.other_cpu)]
    rows = []
    for repetition in range(1, 6):
        # Rotate and reverse to reduce fixed-order drift; save actual order in CSV.
        order = configs[repetition % 3:] + configs[:repetition % 3]
        if repetition % 2 == 0:
            order = list(reversed(order))
        for label, cpu in order:
            name = f'{repetition}-{label}'
            worker = None
            print(name, flush=True)
            with (raw / (name + '-load.stdout')).open('w') as loadout, (raw / (name + '-load.stderr')).open('w') as loaderr:
                try:
                    if cpu is not None:
                        command = ['taskset', '-c', str(cpu)] + java + ['60']
                        (raw / (name + '-load.command.json')).write_text(json.dumps(command) + '\n')
                        worker = subprocess.Popen(command, cwd=ROOT, stdout=loadout, stderr=loaderr)
                        deadline = time.monotonic() + 45
                        while 'warmup complete' not in (raw / (name + '-load.stdout')).read_text():
                            if worker.poll() is not None or time.monotonic() >= deadline:
                                raise RuntimeError('Competitor failed to warm up')
                            time.sleep(0.05)
                        # All JVM threads inherit taskset affinity. Record actual masks before timing.
                        masks = {p.parent.name: p.read_text().split('Cpus_allowed_list:')[1].splitlines()[0].strip()
                                 for p in Path(f'/proc/{worker.pid}/task').glob('*/status')}
                        (raw / (name + '-load.affinity.json')).write_text(json.dumps(masks, indent=2) + '\n')
                        if not masks or set(masks.values()) != {str(cpu)}:
                            raise RuntimeError('Unexpected competitor affinity')
                    command = ['taskset', '-c', str(args.main_cpu)] + java + ['5']
                    if capture(name, command, timeout=45):
                        raise RuntimeError(f'{name} failed')
                    if worker is not None and worker.poll() is not None:
                        raise RuntimeError('Competitor exited before measured process')
                    match = re.search(r'ops=(\d+) elapsed=([\d.]+) s throughput=([\d.]+) Mops/s checksum=(-?\d+)',
                                      (raw / (name + '.stdout')).read_text())
                    if not match:
                        raise RuntimeError('Malformed measurement output')
                    ops, elapsed, throughput, checksum = match.groups()
                    ops, elapsed, throughput = int(ops), float(elapsed), float(throughput)
                    if ops <= 0 or ops % 4096 or elapsed < 5 or abs(ops / elapsed / 1e6 - throughput) > 0.00001:
                        raise RuntimeError('Invalid measurement units/count/duration')
                    rows.append(dict(order=len(rows) + 1, repetition=repetition, scenario=label,
                                     main_cpu=args.main_cpu, competitor_cpu=cpu, ops=ops,
                                     elapsed_seconds=elapsed, throughput_mops=throughput, checksum=int(checksum)))
                    with (output / 'runs.csv').open('w', newline='') as stream:
                        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
                        writer.writeheader()
                        writer.writerows(rows)
                finally:
                    if worker is not None:
                        worker.terminate()
                        try:
                            worker.wait(timeout=5)
                        except subprocess.TimeoutExpired:
                            worker.kill()
                            worker.wait()
                        (raw / (name + '-load.exit')).write_text(str(worker.returncode) + '\n')
            time.sleep(1)
    baseline = statistics.median(r['throughput_mops'] for r in rows if r['scenario'] == 'baseline')
    summaries = []
    for label, cpu in configs:
        values = [r['throughput_mops'] for r in rows if r['scenario'] == label]
        median = statistics.median(values)
        summaries.append(dict(scenario=label, main_cpu=args.main_cpu, competitor_cpu=cpu,
                              median_mops=median, min_mops=min(values), max_mops=max(values),
                              change_percent=(median / baseline - 1) * 100))
    (output / 'summary.json').write_text(json.dumps(summaries, indent=2) + '\n')
    print(json.dumps(summaries, indent=2), flush=True)


if __name__ == '__main__':
    main()
