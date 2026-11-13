"""Check fixed histories, authority and constant-time readiness queries."""
import csv
import hashlib
import json
from pathlib import Path
import statistics
import sys

out = Path(sys.argv[1]); result = []; methods = {}; checksums = {}
for variant in ['before', 'after']:
    root = out / 'history' / variant
    assert json.loads((root / 'exit.json').read_text())['exit_code'] == 0
    rows = list(csv.DictReader((root / 'summary.csv').open()))
    methods[variant] = list(csv.DictReader((root / 'stages.csv').open()))
    for r in csv.DictReader((root / 'sizes.csv').open()):
        n = int(r['history']) + (r['boundary'] == 'after')
        expected = dict(own_orders=n, request_roots=n, bindings=n, reservations=n, gateway_decisions=n,
                        ledger_fills=n, awaiting_markout=n, native_reports=2*n, received_reports=2*n,
                        journal_entries=3*n, pending_reports=0, matching_used_ids=n+2, matching_requests=n+2, active_orders=2)
        assert int(r['size']) == expected[r['collection']], r
    for f in root.glob('h*.bin'):
        digest = hashlib.sha256(f.read_bytes()).hexdigest()
        assert digest == f.with_suffix('.sha256').read_text()
        h = int(f.stem.split('-')[0][1:])
        assert h not in checksums or checksums[h] == digest
        checksums[h] = digest
    for h in [0, 256, 512, 1024, 2048, 4096, 8192]:
        cycles = [r for r in rows if r['kind'] == 'cycle' and int(r['history']) == h]
        assert len(cycles) == 3
        selected = [r for r in methods[variant] if r['kind'] == 'cycle' and int(r['history']) == h]
        query = [r for r in selected if 'OrderLifecycleTracker.reconciliationRequired(' in r['method']]
        validate = [r for r in selected if 'OrderLifecycleTracker.validateCommand(' in r['method']]
        assert len(query) == len(validate) == 3
        assert all(r['calls'] == '11' for r in query) and all(r['calls'] == '1' for r in validate)
        assert not any('OrderLifecycleTracker.recountUnresolvedOrders(' in r['method'] for r in selected)
        result.append(dict(variant=variant, history=h,
            cycle_allocated_bytes=statistics.median(int(r['allocated_bytes']) for r in cycles),
            query_calls=11, query_exclusive_nanos=statistics.median(int(r['exclusive_nanos']) for r in query),
            validate_calls=1, validate_exclusive_nanos=statistics.median(int(r['exclusive_nanos']) for r in validate)))

at8192 = {r['variant']: r for r in result if r['history'] == 8192}
assert at8192['after']['query_exclusive_nanos'] < 10_000
assert at8192['after']['validate_exclusive_nanos'] < 10_000
with (out / 'history-comparison.csv').open('w', newline='') as f:
    w = csv.DictWriter(f, fieldnames=list(result[0])); w.writeheader(); w.writerows(result)
report = dict(at8192=at8192, authority_binaries_verified=42,
              agent_sha256=hashlib.sha256((out / 'history-agent.jar').read_bytes()).hexdigest())
(out / 'history-comparison.json').write_text(json.dumps(report, indent=2))
print(json.dumps(report, indent=2))
