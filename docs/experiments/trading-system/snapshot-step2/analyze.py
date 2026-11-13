"""Inclusive sampled allocation weights; diagnostic whole recording, not exact bytes."""
from collections import Counter
import json
from pathlib import Path
import sys

events = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'))['recording']['events']
callers = Counter()
total = 0
snapshot = 0
for event in events:
    if event['type'] != 'jdk.ObjectAllocationSample':
        continue
    value = event['values']
    weight = value.get('weight', 0)
    total += weight
    frames = (value.get('stackTrace') or {}).get('frames', [])
    for i, frame in enumerate(frames):
        method = frame['method']
        if method['type']['name'] == 'org/hft/risk/PreTradeRiskManager' and method['name'] == 'snapshot':
            snapshot += weight
            if i + 1 < len(frames):
                caller = frames[i + 1]
                m = caller['method']
                callers[f"{m['type']['name']}.{m['name']}:{caller['lineNumber']}"] += weight
            break
print(json.dumps(dict(total_sample_weight=total, risk_snapshot_inclusive_weight=snapshot,
                      snapshot_callers=callers.most_common(),
                      caveat='Whole recording includes warmup/oracle; sampled weights are not exact bytes.'), indent=2))
