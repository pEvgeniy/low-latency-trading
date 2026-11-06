#!/usr/bin/env python3
"""External diagnostics, per-thread affinity and 5 fresh JVMs per configuration."""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import re
import selectors
import signal
import statistics
import subprocess
import time

ROOT = Path(__file__).resolve().parents[3]
SCENARIOS = {
    'S1': (64 * 1024, 100000, 0, 2),
    'S2': (256 * 1024, 100000, 0, 2),
    'S3': (1024 * 1024, 100000, 0, 2),
    'S4': (4 * 1024 * 1024, 100000, 0, 2),
    'S5': (256 * 1024, 0, 0, 2),
    'S6': (4 * 1024 * 1024, 0, 0, 2),
    'C1': (256 * 1024, 100000, 0, 0),
    'C2': (256 * 1024, 100000, 0, 2),
}


def stamp():
    return {'monotonic_ns': time.monotonic_ns(), 'utc_ns': time.time_ns()}


def save_json(path, value):
    path.write_text(json.dumps(value, indent=2) + '\n')


def command(cmd):
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=15, check=True)
    return p.stdout + p.stderr


def parse_nstat(text):
    result = {}
    for line in text.splitlines():
        fields = line.split()
        if fields and fields[0] in ('UdpInErrors', 'UdpRcvbufErrors'):
            result[fields[0]] = int(fields[1])
    if len(result) != 2:
        raise ValueError('missing UDP counters')
    return result


def parse_softnet(text):
    # Only first three stable fields. Preserve all other columns as raw, no guessing.
    rows = [[int(x, 16) for x in line.split()[:3]] for line in text.splitlines()]
    if not rows or any(len(r) != 3 for r in rows):
        raise ValueError('invalid softnet rows')
    return rows


def softnet_delta(before, after):
    if len(before) != len(after):
        raise ValueError('CPU hotplug during measurement')
    return [[(b - a) % (1 << 32) for a, b in zip(x, y)] for x, y in zip(before, after)]


def parse_socket(text, port):
    rows = [line.split() for line in text.splitlines()[1:]]
    selected = [r for r in rows if int(r[1].split(':')[1], 16) == port]
    if len(selected) != 1:
        raise ValueError(f'receiver port {port}: expected one /proc/net/udp row')
    row = selected[0]
    return {'inode': int(row[9]), 'drops': int(row[-1]),
            'rx_queue': int(row[4].split(':')[1], 16)}


def snapshot(directory, label, port):
    times = {'begin': stamp()}
    nstat = command(['nstat', '-az', 'UdpInErrors', 'UdpRcvbufErrors'])
    times['nstat_done'] = stamp()
    softnet = Path('/proc/net/softnet_stat').read_text()
    udp = Path('/proc/net/udp').read_text()
    ss = command(['ss', '-u', '-a', '-n', '-m', '-e'])
    times['end'] = stamp()
    for suffix, text in [('nstat', nstat), ('softnet', softnet), ('udp', udp), ('ss', ss)]:
        (directory / f'{label}.{suffix}').write_text(text)
    socket = parse_socket(udp, port)
    lines = ss.splitlines()
    for i, line in enumerate(lines):
        if re.search(r'\bino:' + str(socket['inode']) + r'\b', line):
            match = re.search(r'\brb(\d+)', '\n'.join(lines[i:i + 2]))
            if match:
                socket['kernel_rb'] = int(match[1])
    if 'kernel_rb' not in socket:
        raise ValueError('receiver kernel rb missing from ss')
    result = {'times': times, 'nstat': parse_nstat(nstat),
              'softnet': parse_softnet(softnet), 'socket': socket}
    save_json(directory / f'{label}.json', result)
    return result


def pin_workers(pid, sender_cpu, receiver_cpu):
    mapping = {}
    for task in Path(f'/proc/{pid}/task').iterdir():
        name = (task / 'comm').read_text().strip()
        if name not in ('FeedGenerator', 'FeedReceiver'):
            continue
        cpu = sender_cpu if name == 'FeedGenerator' else receiver_cpu
        tid = int(task.name)
        os.sched_setaffinity(tid, {cpu})
        actual = sorted(os.sched_getaffinity(tid))
        if actual != [cpu]:
            raise RuntimeError('affinity not applied')
        mapping[name] = {'tid': tid, 'requested_cpu': cpu, 'actual_mask': actual,
                         'status': (task / 'status').read_text()}
    if len(mapping) != 2:
        raise RuntimeError('expected both parked workers')
    return mapping


def read_line(process, selector):
    if not selector.select(timeout=30):
        raise TimeoutError('JVM protocol timeout')
    line = process.stdout.readline()
    if not line:
        raise RuntimeError('JVM ended before DONE M')
    return line


def one_run(directory, scenario, round_no, count):
    directory.mkdir()
    requested, rate, sender_cpu, receiver_cpu = SCENARIOS[scenario]
    cmd = ['java', '-Xms256m', '-Xmx256m', '-cp',
           'trading-orderbook/build/classes/java/schedulerLab',
           'org.hft.experiments.udp.UdpDiagnosticsLab', str(requested), str(rate), str(count)]
    save_json(directory / 'command.json', cmd)
    timing, affinity, actuals, output = {}, {}, {}, []
    monitor = None
    with (directory / 'stderr').open('w') as errors, (directory / 'mpstat.txt').open('w') as mpout:
        process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=errors, text=True, bufsize=1)
        selector = selectors.DefaultSelector()
        selector.register(process.stdout, selectors.EVENT_READ)
        try:
            while True:
                line = read_line(process, selector)
                output.append(line)
                fields = line.split()
                if fields[0] == 'READY':
                    _, stage, port, receive, send = fields
                    actuals[stage] = {'port': int(port), 'java_rcvbuf': int(receive), 'java_sndbuf': int(send)}
                    affinity[stage] = pin_workers(process.pid, sender_cpu, receiver_cpu)
                    if stage == 'M':
                        timing['mpstat_start'] = stamp()
                        monitor = subprocess.Popen(['mpstat', '-P', 'ALL', '1'], stdout=mpout, stderr=mpout)
                        before = snapshot(directory, 'before', int(port))
                        timing['go'] = stamp()
                    process.stdin.write('GO\n')
                    process.stdin.flush()
                elif fields[0] == 'DONE':
                    stage = fields[1]
                    if stage == 'M':
                        timing['done_observed'] = stamp()
                        after = snapshot(directory, 'after', actuals['M']['port'])
                        # Retain the next 1-second mpstat report, including short unpaced windows.
                        elapsed = (time.monotonic_ns() - timing['mpstat_start']['monotonic_ns']) / 1e9
                        time.sleep(max(0, math.ceil(elapsed) + .15 - elapsed))
                        monitor.send_signal(signal.SIGINT)
                        monitor.wait(timeout=5)
                        timing['mpstat_stop'] = stamp()
                    process.stdin.write('ACK\n')
                    process.stdin.flush()
                    if stage == 'M':
                        break
                else:
                    raise RuntimeError('unexpected protocol: ' + line)
            remaining, _ = process.communicate(timeout=10)
            output.append(remaining)
            (directory / 'exit').write_text(str(process.returncode))
            if process.returncode:
                raise RuntimeError('JVM failed')
        finally:
            selector.close()
            if monitor is not None and monitor.poll() is None:
                monitor.terminate()
                monitor.wait(timeout=5)
            if process.poll() is None:
                process.kill()
                process.wait(timeout=5)
            (directory / 'stdout').write_text(''.join(output))
            save_json(directory / 'timing.json', timing)
            save_json(directory / 'affinity.json', affinity)
            save_json(directory / 'actuals.json', actuals)
    row = next(csv.DictReader(remaining.splitlines()))
    per_cpu = softnet_delta(before['softnet'], after['softnet'])
    kernel = {k: after['nstat'][k] - before['nstat'][k] for k in before['nstat']}
    if any(v < 0 for v in kernel.values()):
        raise RuntimeError('kernel counter reset')
    if before['socket']['inode'] != after['socket']['inode']:
        raise RuntimeError('socket identity changed')
    kernel.update(softnet_per_cpu=per_cpu,
                  socket_drops=after['socket']['drops'] - before['socket']['drops'],
                  final_rx_queue=after['socket']['rx_queue'])
    save_json(directory / 'kernel-delta.json', kernel)
    row.update(scenario=scenario, round=round_no, configured_rate=rate,
               requested_rcvbuf=requested, sender_cpu=sender_cpu, receiver_cpu=receiver_cpu,
               buffer_achieved=int(row['rcvbuf']) >= requested,
               kernel_rb=before['socket']['kernel_rb'],
               udp_rcvbuf_errors=kernel['UdpRcvbufErrors'], udp_in_errors=kernel['UdpInErrors'],
               softnet_processed=sum(r[0] for r in per_cpu), softnet_dropped=sum(r[1] for r in per_cpu),
               time_squeeze=sum(r[2] for r in per_cpu), socket_drops=kernel['socket_drops'],
               final_rx_queue=kernel['final_rx_queue'])
    if any(v['java_rcvbuf'] != int(row['rcvbuf']) for v in actuals.values()):
        raise RuntimeError('buffer changed between warmup and measurement')
    return row


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    parser.add_argument('--scenarios', nargs='+', choices=SCENARIOS, default=list(SCENARIOS))
    parser.add_argument('--rounds', type=int, default=5)
    parser.add_argument('--count', type=int, default=100000)
    args = parser.parse_args()
    os.chdir(ROOT)
    if not {0, 1, 2, 3}.issubset(os.sched_getaffinity(0)):
        raise RuntimeError('this placement plan requires vCPUs0..3')
    os.sched_setaffinity(0, {1, 3}) # wrapper/mpstat and JVM housekeeping; worker masks set at READY
    os.environ.update(LC_ALL='C', TZ='UTC', S_TIME_FORMAT='ISO')
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    raw = out / 'raw'
    raw.mkdir()
    metadata = {'time': stamp(), 'scenarios': SCENARIOS, 'count': args.count, 'rounds': args.rounds,
                'housekeeping_mask': [1, 3], 'hashes': {}}
    for pattern in ['trading-orderbook/src/schedulerLab/java/org/hft/experiments/udp/*.java',
                    'trading-orderbook/src/schedulerLabTest/java/org/hft/experiments/udp/*.java',
                    'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/udp/*.class',
                    'docs/experiments/udp-loss/*.py']:
        for p in ROOT.glob(pattern):
            metadata['hashes'][str(p.relative_to(ROOT))] = hashlib.sha256(p.read_bytes()).hexdigest()
    for name, cmd in {
        'kernel': ['uname', '-a'], 'jdk': ['java', '-version'], 'cpu': ['lscpu'],
        'sysctl-before': ['sysctl', 'net.core.rmem_max', 'net.core.rmem_default', 'net.core.wmem_max'],
        'mpstat-version': ['mpstat', '-V'], 'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args'],
        'git-status': ['git', 'status', '--short'], 'git-head': ['git', 'rev-parse', 'HEAD']}.items():
        (raw / (name + '.txt')).write_text(command(cmd))
    save_json(out / 'metadata.json', metadata)
    rows = []
    # Buffer matrix first, placement comparison second; rotate within each group.
    for group in [[s for s in args.scenarios if s.startswith('S')], [s for s in args.scenarios if s.startswith('C')]]:
        if not group:
            continue
        for round_no in range(1, args.rounds + 1):
            offset = (round_no - 1) % len(group)
            for scenario in group[offset:] + group[:offset]:
                name = f'{round_no}-{scenario}'
                row = one_run(raw / name, scenario, round_no, args.count)
                rows.append(row)
                with (out / 'results.csv').open('w', newline='') as f:
                    writer = csv.DictWriter(f, fieldnames=list(rows[0]))
                    writer.writeheader()
                    writer.writerows(rows)
                print(name, 'actual', row['rcvbuf'], 'missing', row['missing'],
                      'RcvbufErrors', row['udp_rcvbuf_errors'], 'socket_drops', row['socket_drops'],
                      'p99 ns', row['p99_ns'], flush=True)
                time.sleep(1)
    summary = {}
    metrics = ['missing', 'received', 'send_msg_s', 'receive_msg_s', 'p50_ns', 'p99_ns', 'p999_ns',
               'max_ns', 'process_cpu_percent', 'udp_rcvbuf_errors', 'udp_in_errors', 'socket_drops',
               'softnet_dropped', 'time_squeeze']
    for scenario in args.scenarios:
        selected = [r for r in rows if r['scenario'] == scenario]
        summary[scenario] = {k: {'median': statistics.median(float(r[k]) for r in selected),
                                 'min': min(float(r[k]) for r in selected),
                                 'max': max(float(r[k]) for r in selected),
                                 'sum': sum(float(r[k]) for r in selected)} for k in metrics}
    save_json(out / 'summary.json', summary)
    (raw / 'sysctl-after.txt').write_text(command(['sysctl', 'net.core.rmem_max', 'net.core.rmem_default', 'net.core.wmem_max']))
    (raw / 'processes-after.txt').write_text(command(['ps', '-eo', 'pid,comm,pcpu,args']))


if __name__ == '__main__':
    main()
