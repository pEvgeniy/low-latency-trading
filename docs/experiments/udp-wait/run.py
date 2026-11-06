#!/usr/bin/env python3
"""LLT-014.2: read wait modes, common placement/buffer, external boundary counters."""
import argparse
import csv
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import selectors
import statistics
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('udp_loss_helpers', ROOT / 'docs/experiments/udp-loss/run.py')
helpers = importlib.util.module_from_spec(spec)
spec.loader.exec_module(helpers)


def parse_switches(text):
    result = {}
    for key in ('voluntary_ctxt_switches', 'nonvoluntary_ctxt_switches'):
        match = re.search(r'^' + key + r':\s*(\d+)\s*$', text, re.M)
        if not match:
            raise ValueError('missing /proc task counter: ' + key)
        result[key] = int(match[1])
    return result


def task_snapshot(directory, label, pid, tid):
    when = helpers.stamp()
    text = Path(f'/proc/{pid}/task/{tid}/status').read_text()
    (directory / f'{label}.task-status').write_text(text)
    result = {'time': when, 'pid': pid, 'tid': tid, 'switches': parse_switches(text)}
    helpers.save_json(directory / f'{label}.task.json', result)
    return result


def one_run(directory, mode, rate, round_no, diagnostics, sudo_password):
    directory.mkdir()
    cmd = ['java', '-Xms256m', '-Xmx256m', '-cp',
           'trading-orderbook/build/classes/java/schedulerLab',
           'org.hft.experiments.udp.UdpDiagnosticsLab', '262144', str(rate), '100000', mode]
    helpers.save_json(directory / 'command.json', cmd)
    timing, affinity, actuals, output = {}, {}, {}, []
    monitors = []
    with (directory / 'stderr').open('w') as errors, (directory / 'pidstat.txt').open('w') as pidout, \
            (directory / 'perf.stderr').open('w') as perferr:
        process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=errors, text=True, bufsize=1)
        selector = selectors.DefaultSelector()
        selector.register(process.stdout, selectors.EVENT_READ)
        try:
            while True:
                line = helpers.read_line(process, selector)
                output.append(line)
                fields = line.split()
                if fields[0] == 'READY':
                    _, stage, port, receive, send = fields
                    actuals[stage] = {'port': int(port), 'java_rcvbuf': int(receive), 'java_sndbuf': int(send)}
                    affinity[stage] = helpers.pin_workers(process.pid, 0, 2)
                    if stage == 'M':
                        tid = affinity[stage]['FeedReceiver']['tid']
                        if diagnostics:
                            timing['pidstat_start'] = helpers.stamp()
                            monitors.append(subprocess.Popen(['pidstat', '-t', '-u', '-w', '-p', str(process.pid), '1'],
                                                             stdout=pidout, stderr=pidout))
                            if sudo_password is not None:
                                perf_cmd = ['sudo', '-S', '-p', '', 'perf', 'stat', '-x', ';', '-e',
                                            'context-switches,cpu-migrations,task-clock', '-t', str(tid),
                                            '-o', str(directory / 'perf.csv'), '--', 'sleep', '3']
                                helpers.save_json(directory / 'perf.command.json', perf_cmd)
                                timing['perf_start'] = helpers.stamp()
                                perf = subprocess.Popen(perf_cmd, stdin=subprocess.PIPE, stdout=perferr,
                                                        stderr=perferr, text=True)
                                perf.stdin.write(sudo_password + '\n')
                                perf.stdin.flush()
                                perf.stdin.close()
                                monitors.append(perf)
                                time.sleep(.2) # attach/setup is outside the diagnostic traffic window
                                if perf.poll() is not None:
                                    raise RuntimeError('perf attach failed; see perf.stderr')
                        before = helpers.snapshot(directory, 'before', int(port))
                        before_task = task_snapshot(directory, 'before', process.pid, tid)
                        timing['go'] = helpers.stamp()
                    process.stdin.write('GO\n')
                    process.stdin.flush()
                elif fields[0] == 'DONE':
                    stage = fields[1]
                    if stage == 'M':
                        timing['done_observed'] = helpers.stamp()
                        after_task = task_snapshot(directory, 'after', process.pid, tid)
                        after = helpers.snapshot(directory, 'after', actuals['M']['port'])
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
            if diagnostics:
                # perf sleep3 bounds the diagnostic interval; it is not a latency baseline.
                for monitor in monitors[1:]:
                    monitor.wait(timeout=8)
                    if monitor.returncode:
                        raise RuntimeError('perf failed; see perf.stderr')
                    timing['perf_end'] = helpers.stamp()
        finally:
            selector.close()
            for monitor in monitors:
                if monitor.poll() is None:
                    monitor.terminate()
                    monitor.wait(timeout=8)
            if diagnostics:
                timing['diagnostics_stop'] = helpers.stamp()
            if process.poll() is None:
                process.kill()
                process.wait(timeout=5)
            (directory / 'stdout').write_text(''.join(output))
            helpers.save_json(directory / 'timing.json', timing)
            helpers.save_json(directory / 'affinity.json', affinity)
            helpers.save_json(directory / 'actuals.json', actuals)
    row = next(csv.DictReader(remaining.splitlines()))
    kernel = {k: after['nstat'][k] - before['nstat'][k] for k in before['nstat']}
    kernel['socket_drops'] = after['socket']['drops'] - before['socket']['drops']
    kernel['final_rx_queue'] = after['socket']['rx_queue']
    kernel['softnet_per_cpu'] = helpers.softnet_delta(before['softnet'], after['softnet'])
    if before['socket']['inode'] != after['socket']['inode'] or any(kernel[k] < 0 for k in before['nstat']):
        raise RuntimeError('kernel/socket counter identity changed')
    helpers.save_json(directory / 'kernel-delta.json', kernel)
    switches = {k: after_task['switches'][k] - before_task['switches'][k] for k in before_task['switches']}
    if any(value < 0 for value in switches.values()):
        raise RuntimeError('task counter reset')
    row.update(scenario=f'{mode}-{rate}', round=round_no, configured_rate=rate,
               requested_rcvbuf=262144, sender_cpu=0, receiver_cpu=2,
               kernel_rb=before['socket']['kernel_rb'],
               udp_rcvbuf_errors=kernel['UdpRcvbufErrors'], udp_in_errors=kernel['UdpInErrors'],
               socket_drops=kernel['socket_drops'], final_rx_queue=kernel['final_rx_queue'],
               voluntary_ctxt_switches=switches['voluntary_ctxt_switches'],
               involuntary_ctxt_switches=switches['nonvoluntary_ctxt_switches'],
               receiver_cpu_percent=100 * int(row['receiver_cpu_ns']) / int(row['wall_ns']))
    if row['mode'] != mode or any(v['java_rcvbuf'] != 262144 for v in actuals.values()):
        raise RuntimeError('mode/buffer contract not achieved')
    return row


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    parser.add_argument('--rounds', type=int, default=5)
    parser.add_argument('--rates', nargs='+', type=int, choices=[10000, 100000], default=[10000, 100000])
    parser.add_argument('--modes', nargs='+', choices=['BLOCKING', 'SELECTOR', 'SPIN'],
                        default=['BLOCKING', 'SELECTOR', 'SPIN'])
    parser.add_argument('--diagnostics', action='store_true')
    parser.add_argument('--sudo-perf', action='store_true', help='Read sudo credential from stdin; never persist it')
    args = parser.parse_args()
    if args.sudo_perf and not args.diagnostics:
        parser.error('--sudo-perf requires --diagnostics')
    password = sys.stdin.readline().rstrip('\n') if args.sudo_perf else None
    os.chdir(ROOT)
    if not {0, 1, 2, 3}.issubset(os.sched_getaffinity(0)):
        raise RuntimeError('expected vCPUs0..3')
    os.sched_setaffinity(0, {1, 3})
    os.environ.update(LC_ALL='C', TZ='UTC', S_TIME_FORMAT='ISO')
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    raw = out / 'raw'
    raw.mkdir()
    scenarios = [(mode, rate) for rate in args.rates for mode in args.modes]
    metadata = {'time': helpers.stamp(), 'scenarios': scenarios, 'rounds': args.rounds,
                'count': 100000, 'diagnostics': args.diagnostics, 'sudo_perf': args.sudo_perf,
                'housekeeping_mask': [1, 3], 'hashes': {}}
    for pattern in ['trading-orderbook/src/schedulerLab/java/org/hft/experiments/udp/*.java',
                    'trading-orderbook/src/schedulerLabTest/java/org/hft/experiments/udp/*.java',
                    'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/udp/*.class',
                    'docs/experiments/udp-wait/*.py', 'docs/experiments/udp-loss/run.py']:
        for p in ROOT.glob(pattern):
            metadata['hashes'][str(p.relative_to(ROOT))] = hashlib.sha256(p.read_bytes()).hexdigest()
    for name, cmd in {'kernel': ['uname', '-a'], 'jdk': ['java', '-version'], 'cpu': ['lscpu'],
                      'sysctl-before': ['sysctl', 'net.core.rmem_max', 'net.core.rmem_default', 'kernel.perf_event_paranoid'],
                      'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args'],
                      'git-status': ['git', 'status', '--short'], 'git-head': ['git', 'rev-parse', 'HEAD']}.items():
        (raw / f'{name}.txt').write_text(helpers.command(cmd))
    helpers.save_json(out / 'metadata.json', metadata)
    rows = []
    for round_no in range(1, args.rounds + 1):
        offset = (round_no - 1) % len(scenarios)
        for mode, rate in scenarios[offset:] + scenarios[:offset]:
            name = f'{round_no}-{mode}-{rate}'
            row = one_run(raw / name, mode, rate, round_no, args.diagnostics, password)
            rows.append(row)
            with (out / 'results.csv').open('w', newline='') as f:
                writer = csv.DictWriter(f, fieldnames=list(rows[0]))
                writer.writeheader()
                writer.writerows(rows)
            print(name, 'missing', row['missing'], 'p50/p99 ns', row['p50_ns'], row['p99_ns'],
                  'receiver CPU%', round(row['receiver_cpu_percent'], 2),
                  'csw', row['voluntary_ctxt_switches'], row['involuntary_ctxt_switches'], flush=True)
            time.sleep(1)
    metrics = ['missing', 'received', 'send_msg_s', 'receive_msg_s', 'p50_ns', 'p99_ns', 'p999_ns',
               'max_ns', 'receiver_cpu_ns', 'receiver_cpu_percent', 'process_cpu_percent',
               'voluntary_ctxt_switches', 'involuntary_ctxt_switches', 'empty_reads', 'select_calls',
               'readiness_events', 'udp_rcvbuf_errors', 'socket_drops']
    summary = {}
    for mode, rate in scenarios:
        name = f'{mode}-{rate}'
        selected = [r for r in rows if r['scenario'] == name]
        summary[name] = {k: {'median': statistics.median(float(r[k]) for r in selected),
                             'min': min(float(r[k]) for r in selected), 'max': max(float(r[k]) for r in selected)}
                         for k in metrics}
    helpers.save_json(out / 'summary.json', summary)
    (raw / 'sysctl-after.txt').write_text(helpers.command(['sysctl', 'net.core.rmem_max', 'net.core.rmem_default', 'kernel.perf_event_paranoid']))
    (raw / 'processes-after.txt').write_text(helpers.command(['ps', '-eo', 'pid,comm,pcpu,args']))


if __name__ == '__main__':
    main()
