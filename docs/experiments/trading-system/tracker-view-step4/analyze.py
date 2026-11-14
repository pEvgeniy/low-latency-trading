"""Inclusive allocation sample weights for tracker views and reconciliation callers."""
from collections import Counter
import json
from pathlib import Path
import sys

events = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'))['recording']['events']
total = view = reconciliation_view = 0
callers = Counter()
first_sites = Counter()
for event in events:
    if event['type'] != 'jdk.ObjectAllocationSample':
        continue
    value = event['values']
    weight = value.get('weight', 0)
    total += weight
    frames = (value.get('stackTrace') or {}).get('frames', [])
    methods = [(f['method']['type']['name'], f['method']['name']) for f in frames]
    for frame in frames:
        method = frame['method']
        if method['type']['name'].startswith('org/hft/'):
            first_sites[f"{method['type']['name']}.{method['name']}:{frame['lineNumber']}"] += weight
            break
    target = ('org/hft/orders/OrderLifecycleTracker', 'view')
    if target not in methods:
        continue
    view += weight
    if ('org/hft/risk/PreTradeRiskManager', 'requiresReconciliation') in methods:
        reconciliation_view += weight
    index = methods.index(target)
    if index + 1 < len(frames):
        owner, name = methods[index + 1]
        callers[f"{owner}.{name}:{frames[index + 1]['lineNumber']}"] += weight
print(json.dumps(dict(total_sample_weight=total, tracker_view_inclusive_weight=view,
                      reconciliation_tracker_view_weight=reconciliation_view,
                      view_callers=callers.most_common(), first_business_sites=first_sites.most_common(15),
                      caveat='Sampled whole recording weights, including warmup/oracle; not exact measured bytes.'), indent=2))
