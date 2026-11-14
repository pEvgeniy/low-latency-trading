"""Separate method/alloc diagnostic, unchanged HistoryGrowthMain and corrected agent."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[4]
p = argparse.ArgumentParser()
p.add_argument('--output', type=Path, required=True)
p.add_argument('--variant', choices=['before', 'after'], required=True)
args = p.parse_args(); out = args.output.resolve()
directory = out / 'history' / args.variant
directory.mkdir(parents=True, exist_ok=False)
java = (ROOT / 'trading-system/build/performance-java.txt').read_text().strip()
command = [java, '-Xms256m', '-Xmx768m',
           '--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED',
           '--add-exports=java.base/jdk.internal.org.objectweb.asm.tree=ALL-UNNAMED',
           '-javaagent:' + str(out / 'history-agent.jar'),
           '-cp', (out / args.variant / 'classpath.txt').read_text(), 'org.hft.simulation.HistoryGrowthMain',
           str(directory), '0', '3', 'false']
(directory / 'command.json').write_text(json.dumps(command, indent=2))
with (directory / 'stdout.log').open('w') as f:
    result = subprocess.run(command, cwd=ROOT, stdout=f, stderr=subprocess.STDOUT, timeout=300)
(directory / 'exit.json').write_text(json.dumps(dict(exit_code=result.returncode)))
assert result.returncode == 0
rows = list(csv.DictReader((directory / 'summary.csv').open()))
assert len(rows) == 84 and sum(r['kind'] == 'cycle' for r in rows) == 21
assert list(csv.DictReader((directory / 'stages.csv').open()))
for file in directory.glob('h*.bin'):
    assert hashlib.sha256(file.read_bytes()).hexdigest() == file.with_suffix('.sha256').read_text()
print(json.dumps(dict(variant=args.variant, fixed_history_cycles=21, correctness='PASS')))
