"""Fixed prepared histories; sequential isolated JVMs, diagnostics separate from timings."""
import argparse
import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[4]
EXPORTS = ['--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED',
           '--add-exports=java.base/jdk.internal.org.objectweb.asm.tree=ALL-UNNAMED']


def main():
    p = argparse.ArgumentParser()
    p.add_argument('action', choices=['capture', 'run'])
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--kind', choices=['timing', 'stages', 'gc'], default='timing')
    p.add_argument('--fork', type=int, default=0)
    p.add_argument('--agent', default='agent.jar')
    args = p.parse_args(); out = args.output.resolve()
    java = Path((ROOT / 'trading-system/build/performance-java.txt').read_text().strip())
    if args.action == 'capture':
        sys.dont_write_bytecode = True
        spec = importlib.util.spec_from_file_location('freeze', ROOT / 'docs/experiments/trading-system/snapshot-step2/run.py')
        helper = importlib.util.module_from_spec(spec); spec.loader.exec_module(helper)
        helper.capture(out, 'baseline')
        agent = out / 'agent'; agent.mkdir()
        shutil.copyfile(Path(__file__).parent / 'agent/HistoryAgent.java', agent / 'HistoryAgent.java')
        compile_command = [str(java.parent / 'javac.exe'), *EXPORTS, '-d', str(agent / 'classes'), str(agent / 'HistoryAgent.java')]
        subprocess.run(compile_command, check=True, cwd=ROOT)
        (agent / 'MANIFEST.MF').write_text('Manifest-Version: 1.0\nPremain-Class: org.hft.profiler.HistoryAgent\n\n')
        subprocess.run([str(java.parent / 'jar.exe'), '--create', '--file', str(out / 'agent.jar'),
                        '--manifest', str(agent / 'MANIFEST.MF'), '-C', str(agent / 'classes'), '.'], check=True, cwd=ROOT)
        (out / 'agent-compile-command.json').write_text(json.dumps(compile_command, indent=2))
        shutil.copyfile(__file__, out / 'run.py')
        manifest = {p.relative_to(out).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                    for p in agent.rglob('*') if p.is_file()}
        manifest['agent.jar'] = hashlib.sha256((out / 'agent.jar').read_bytes()).hexdigest()
        (out / 'agent-sha256.json').write_text(json.dumps(manifest, indent=2))
        return
    fork = out / 'raw' / f'{args.kind}-{args.fork}'
    fork.mkdir(parents=True, exist_ok=False)
    command = [str(java), '-Xms256m', '-Xmx768m']
    if args.kind == 'stages':
        command += [*EXPORTS, '-javaagent:' + str(out / args.agent)]
    command += ['-cp', (out / 'baseline/classpath.txt').read_text(), 'org.hft.simulation.HistoryGrowthMain',
                str(fork), str(args.fork), '3', str(args.kind == 'gc').lower()]
    (fork / 'command.json').write_text(json.dumps(command, indent=2))
    with (fork / 'stdout.log').open('w') as f:
        result = subprocess.run(command, cwd=ROOT, stdout=f, stderr=subprocess.STDOUT, timeout=300)
    (fork / 'exit.json').write_text(json.dumps({'exit_code': result.returncode}))
    assert result.returncode == 0, fork
    rows = list(csv.DictReader((fork / 'summary.csv').open()))
    assert len([r for r in rows if r['kind'] == 'cycle']) == 21
    assert len(rows) == (596 if args.kind == 'gc' else 84)
    for path in fork.glob('h*.bin'):
        assert hashlib.sha256(path.read_bytes()).hexdigest() == path.with_suffix('.sha256').read_text()
    stages = list(csv.DictReader((fork / 'stages.csv').open()))
    assert bool(stages) == (args.kind == 'stages')
    if args.kind == 'gc':
        export = [str(java.parent / 'jfr.exe'), 'print', '--json', '--events',
                  'org.hft.HistoryCycle,jdk.GCPhasePause,jdk.GarbageCollection,jdk.ExecutionSample', str(fork / 'profile.jfr')]
        (fork / 'export-command.json').write_text(json.dumps(export, indent=2))
        with (fork / 'events.json').open('w') as f:
            subprocess.run(export, check=True, cwd=ROOT, stdout=f, timeout=60)
    print(json.dumps(dict(fork=fork.name, cycles=21, correctness='PASS', authority_files=21)), flush=True)


if __name__ == '__main__':
    main()
