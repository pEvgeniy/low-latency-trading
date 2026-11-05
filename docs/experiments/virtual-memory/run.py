#!/usr/bin/env python3
"""LLT-012.3: fresh sequential JVMs; no system policy changes."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
CLASS = 'org.hft.experiments.memory.VirtualMemoryLab'
SOURCE = ROOT / 'trading-orderbook/src/schedulerLab/java/org/hft/experiments/memory/VirtualMemoryLab.java'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    if sys.platform != 'linux' or os.sysconf('SC_PAGE_SIZE') != 4096:
        parser.error('Linux with 4096-byte base pages required')
    if __import__('shutil').disk_usage('/tmp').free < 128 * 1024 * 1024:
        parser.error('Need at least 128 MiB free in /tmp')
    output = (ROOT / args.output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    raw = output / 'raw'
    raw.mkdir()

    def capture(name, command, timeout=120):
        (raw / (name + '.command.json')).write_text(json.dumps(command) + '\n')
        with (raw / (name + '.stdout')).open('w') as out, (raw / (name + '.stderr')).open('w') as err:
            try:
                result = subprocess.run(command, cwd=ROOT, stdout=out, stderr=err, timeout=timeout)
                code = result.returncode
            except subprocess.TimeoutExpired:
                (raw / (name + '.exit')).write_text('124\n')
                raise
        (raw / (name + '.exit')).write_text(str(code) + '\n')
        if code:
            raise RuntimeError(f'{name} failed: exit {code}')
        return (raw / (name + '.stdout')).read_text()

    for name, command in {
        'kernel': ['uname', '-a'], 'cpu': ['lscpu'], 'java': ['java', '-version'],
        'pagesize': ['getconf', 'PAGESIZE'], 'tmp-space': ['df', '-h', '/tmp'],
        'tmp-mount': ['findmnt', '-T', '/tmp'], 'meminfo': ['cat', '/proc/meminfo'],
        'git-head': ['git', 'rev-parse', 'HEAD'], 'git-status': ['git', 'status', '--short'],
        'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu'],
    }.items():
        capture(name, command)
    thp_root = Path('/sys/kernel/mm/transparent_hugepage')
    thp = {str(p): p.read_text().strip() for p in
           [thp_root / 'enabled', thp_root / 'defrag', thp_root / 'shmem_enabled',
            *sorted(thp_root.glob('hugepages-*kB/enabled'))] if p.is_file()}
    (output / 'thp.json').write_text(json.dumps(thp, indent=2) + '\n')
    classfile = ROOT / ('trading-orderbook/build/classes/java/schedulerLab/' + CLASS.replace('.', '/') + '.class')
    metadata = dict(started_utc=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                    page_bytes=4096, allowed_cpus=sorted(os.sched_getaffinity(0)), affinity='unmodified',
                    warmup_steps=2_000_000, measurement_steps=20_000_000, seed=42,
                    repetitions=5, hashes={str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
                    for p in (SOURCE, classfile, Path(__file__).resolve())})
    (output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')
    java = ['java', '-Xms256m', '-Xmx256m', '-Djava.io.tmpdir=/tmp']
    cp = ['-cp', 'trading-orderbook/build/classes/java/schedulerLab', CLASS]
    rows = []
    fields = ['round', 'position', 'mode', 'size', 'pass', 'ms', 'ns_per_access', 'minor', 'major', 'checksum']
    with (output / 'runs.csv').open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        # Include faults in each round as five independent first/second-touch pairs.
        configs = [('faults', 64), ('chase', 256), ('chase', 4096), ('chase', 16384)]
        for round_id in range(1, 6):
            shift = (round_id - 1) % len(configs)
            order = configs[shift:] + configs[:shift]
            if round_id % 2 == 0:
                order = list(reversed(order))
            for position, (mode, size) in enumerate(order, 1):
                name = f'{round_id}-{position}-{mode}-{size}'
                command = java + [f'-Dllt.smaps.output={raw / (name + ".smaps")}'] + cp + [mode, str(size)]
                text = capture(name, command)
                if mode == 'faults':
                    values = re.findall(r'(first|second): ([0-9.]+) ms, minor=(\d+), major=(\d+)', text)
                    if [v[0] for v in values] != ['first', 'second']:
                        raise RuntimeError('Missing fault passes')
                    new_rows = [dict(pass_=p, ms=float(ms), minor=int(mi), major=int(ma)) for p, ms, mi, ma in values]
                else:
                    match = re.fullmatch(r'pages=(\d+), workingSet=([0-9.]+) MiB, ns/access=([0-9.]+), minor=(\d+), major=(\d+), checksum=(\d+)\s*', text)
                    if not match or int(match[1]) != size or float(match[2]) != size / 256:
                        raise RuntimeError('Invalid chase output')
                    new_rows = [dict(pass_='measured', ns_per_access=float(match[3]),
                                     minor=int(match[4]), major=int(match[5]), checksum=int(match[6]))]
                for row in new_rows:
                    row['pass'] = row.pop('pass_')
                    row.update(round=round_id, position=position, mode=mode, size=size)
                    rows.append(row)
                    writer.writerow(row)
                stream.flush()
                print(name + ': ' + text.strip().replace('\n', '; '), flush=True)
                time.sleep(1)
    summary = []
    for mode, size, phase in [('faults', 64, 'first'), ('faults', 64, 'second'),
                              *[('chase', s, 'measured') for s in (256, 4096, 16384)]]:
        subset = [r for r in rows if (r['mode'], r['size'], r['pass']) == (mode, size, phase)]
        metric = 'ms' if mode == 'faults' else 'ns_per_access'
        if len(subset) != 5:
            raise RuntimeError('Incomplete suite')
        if mode == 'chase' and len({r['checksum'] for r in subset}) != 1:
            raise RuntimeError('Inconsistent checksums')
        summary.append(dict(mode=mode, size=size, phase=phase, metric=metric,
                            median=statistics.median(r[metric] for r in subset),
                            minimum=min(r[metric] for r in subset), maximum=max(r[metric] for r in subset),
                            minor_range=[min(r['minor'] for r in subset), max(r['minor'] for r in subset)],
                            major_range=[min(r['major'] for r in subset), max(r['major'] for r in subset)]))
    (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    capture('processes-after', ['ps', '-eo', 'pid,comm,pcpu,args', '--sort=-pcpu'])
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
