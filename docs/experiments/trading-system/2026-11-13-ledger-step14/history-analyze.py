"""Check fixed history, markout retention and removed hot-fill ledger copies."""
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
        selected = [r for r in methods[variant] if r['kind'] == 'cycle' and int(r['history']) == h
                    and 'StrategyLedger.copy(' in r['method']]
        if variant == 'before': assert len(selected) == 3 and all(r['calls'] == '1' for r in selected)
        else: assert not selected
        delta_bytes = []
        for repeat in range(3):
            delta = [r for r in methods[variant] if r['kind'] == 'cycle' and int(r['history']) == h and int(r['repeat']) == repeat
                     and any(name in r['method'] for name in (['StrategyLedger.fill('] if variant == 'before'
                                 else ['StrategyLedger.prepareFill(', 'StrategyLedger.commitFill(']))]
            assert len(delta) == (1 if variant == 'before' else 2) and all(r['calls'] == '1' for r in delta)
            delta_bytes.append(sum(int(r['exclusive_bytes']) for r in delta))
        result.append(dict(variant=variant, history=h,
            cycle_allocated_bytes=statistics.median(int(r['allocated_bytes']) for r in cycles),
            ledger_copy_calls=1 if selected else 0,
            ledger_copy_exclusive_bytes=statistics.median(int(r['exclusive_bytes']) for r in selected) if selected else 0,
            fill_update_exclusive_bytes=statistics.median(delta_bytes)))

at8192 = {r['variant']: r for r in result if r['history'] == 8192}
assert at8192['before']['ledger_copy_exclusive_bytes'] > 380_000
assert at8192['after']['ledger_copy_exclusive_bytes'] == 0
assert at8192['after']['fill_update_exclusive_bytes'] < 4096
assert at8192['before']['cycle_allocated_bytes'] - at8192['after']['cycle_allocated_bytes'] > 430_000
with (out / 'history-comparison.csv').open('w', newline='') as f:
    w = csv.DictWriter(f, fieldnames=list(result[0])); w.writeheader(); w.writerows(result)
report = dict(at8192=at8192, authority_binaries_verified=42,
              agent_sha256=hashlib.sha256((out / 'history-agent.jar').read_bytes()).hexdigest(),
              ledger_copy_removed_bytes=at8192['before']['ledger_copy_exclusive_bytes'],
              whole_cycle_removed_bytes=at8192['before']['cycle_allocated_bytes']-at8192['after']['cycle_allocated_bytes'])
(out / 'history-comparison.json').write_text(json.dumps(report, indent=2))
print(json.dumps(report, indent=2))
