"""One bounded diagnostic fork at a time; custom phase markers allow measured-only JFR analysis."""
import argparse
import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
EVENTS = 'org.hft.BenchmarkMeasurement,jdk.ExecutionSample,jdk.NativeMethodSample,jdk.ObjectAllocationSample,jdk.Compilation,jdk.Deoptimization,jdk.GarbageCollection,jdk.JavaMonitorEnter,jdk.ThreadPark,jdk.CPULoad'


def main():
    p = argparse.ArgumentParser()
    p.add_argument('action', choices=['capture', 'run'])
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--variant', choices=['default', 'c1'], default='default')
    p.add_argument('--fork', type=int, default=0)
    p.add_argument('--snapshot', default='instrumented')
    p.add_argument('--recording', choices=['full', 'off'], default='full')
    args = p.parse_args()
    out = args.output.resolve()
    java = Path((ROOT / 'trading-system/build/performance-java.txt').read_text().strip())
    if args.action == 'capture':
        spec = importlib.util.spec_from_file_location('freeze', ROOT / 'docs/experiments/trading-system/snapshot-step2/run.py')
        helper = importlib.util.module_from_spec(spec)
        sys.dont_write_bytecode = True
        spec.loader.exec_module(helper)
        helper.capture(out, args.snapshot)
        shutil.copyfile(__file__, out / ('runner-' + args.snapshot + '.py'))
        if (out / 'diagnostic.jfc').exists():
            return
        tree = ET.parse(java.parent.parent / 'lib/jfr/profile.jfc')
        setting = tree.getroot().find("event[@name='jdk.Compilation']/setting[@name='threshold']")
        setting.text = '0 ms'
        setting.attrib.pop('control', None)
        event = ET.SubElement(tree.getroot(), 'event', {'name': 'org.hft.BenchmarkMeasurement'})
        ET.SubElement(event, 'setting', {'name': 'enabled'}).text = 'true'
        ET.SubElement(event, 'setting', {'name': 'stackTrace'}).text = 'false'
        tree.write(out / 'diagnostic.jfc', encoding='utf-8', xml_declaration=True)
        return
    fork = out / 'raw' / f'{args.variant}-{args.recording}-{args.fork}'
    fork.mkdir(parents=True, exist_ok=False)
    command = [str(java), '-Xms256m', '-Xmx768m', '--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED',
               '-Dllt.windowEvents=256', '-Dllt.prewarmRounds=5', '-Dllt.measurementRepeats=3', '-Dllt.jfrPhase=true']
    if args.recording == 'full':
        command += ['-XX:FlightRecorderOptions=stackdepth=128',
                    f'-XX:StartFlightRecording=filename={fork / "profile.jfr"},settings={out / "diagnostic.jfc"},dumponexit=true']
    if args.variant == 'c1':
        command += ['-XX:TieredStopAtLevel=1']
    command += ['-cp', (out / args.snapshot / 'classpath.txt').read_text(), 'org.hft.simulation.WarmupComparisonMain',
                'DIRECT', 'W2', 'CAPACITY', '10000', '2048', '256', '1024', '2402', 'true', str(fork), 'FIFO']
    (fork / 'command.json').write_text(json.dumps(command, indent=2))
    with (fork / 'stdout.log').open('w') as log:
        result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, timeout=120)
    (fork / 'exit.json').write_text(json.dumps({'exit_code': result.returncode}))
    if result.returncode:
        raise RuntimeError(f'Failed: {fork}')
    rows = list(csv.DictReader((fork / 'sequence.csv').open()))
    assert len(rows) == 8 and len({r['checksum'] for r in rows}) == 1
    for row in rows:
        phase = fork / (row['phase'] + '-' + row['index'])
        assert hashlib.sha256((phase / 'verified-authority.bin').read_bytes()).hexdigest() == row['checksum']
        properties = dict(line.split('=', 1) for line in (phase / 'summary.properties').read_text().splitlines()
                          if line and not line.startswith('#') and '=' in line)
        assert properties['correctness'] == 'PASS'
        assert properties['ordersSent'] == properties['ordersCompleted'] == properties['fills'] == '2048'
        assert properties['outstanding'] == properties['gatewayQueuedAtEnd'] == properties['rejected'] == properties['notSent'] == '0'
    if args.recording == 'full':
        export = [str(java.parent / 'jfr.exe'), 'print', '--json', '--stack-depth', '128', '--events', EVENTS, str(fork / 'profile.jfr')]
        (fork / 'export-command.json').write_text(json.dumps(export, indent=2))
        with (fork / 'events.json').open('w') as f:
            subprocess.run(export, cwd=ROOT, stdout=f, check=True, timeout=30)
    print(json.dumps(dict(variant=args.variant, recording=args.recording, fork=args.fork, phases=len(rows), checksum=rows[0]['checksum'], status='PASS')), flush=True)


if __name__ == '__main__':
    main()
