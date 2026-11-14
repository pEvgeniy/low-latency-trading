"""Pair differences and medians from the bounded experiment; validates frozen artifacts."""
import csv
import hashlib
import json
from pathlib import Path
import statistics
import sys

out = Path(sys.argv[1])
rows = list(csv.DictReader((out / 'summary.csv').open()))
metrics = ['bytes_per_event', 'elapsed_ms', 'gc_count', 'ingress_p99_ms',
           'fullCycle_p99_ms', 'scheduledFullCycle_p99_ms']
result = {}
for rate in ['0', '10000']:
    medians = {}
    for variant in ['before', 'after']:
        group = [r for r in rows if r['rate'] == rate and r['variant'] == variant]
        assert len(group) == 3
        medians[variant] = {k: statistics.median(float(r[k]) for r in group) for k in metrics}
    pairs = []
    for pair in ['0', '1', '2']:
        group = {r['variant']: r for r in rows if r['rate'] == rate and r['pair'] == pair}
        changes = {k: 100 * (1 - float(group['after'][k]) / float(group['before'][k])) for k in metrics}
        pairs.append(dict(pair=int(pair), percent_reduction=changes))
    result[rate] = dict(medians=medians, pairs=pairs)
assert len({r['checksum'] for r in rows}) == 1
verified = 0
for variant in ['before', 'after']:
    base = out / variant
    for name, expected in json.loads((base / 'sha256.json').read_text()).items():
        assert hashlib.sha256((base / name).read_bytes()).hexdigest() == expected, name
        verified += 1
for row in rows:
    path = out / 'raw' / row['name'] / 'verified-authority.bin'
    assert hashlib.sha256(path.read_bytes()).hexdigest() == row['checksum']
result['verified_manifest_entries'] = verified
result['authority_hashes_verified'] = len(rows)
(out / 'comparison.json').write_text(json.dumps(result, indent=2))
print(json.dumps(result, indent=2))
