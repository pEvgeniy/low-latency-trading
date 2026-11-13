"""Sampled whole-recording allocation weights for journal copying in tracker candidates."""
from collections import Counter
import json
from pathlib import Path
import sys

events = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'))['recording']['events']
total = tracker_copy = journal_copy = 0
sites = Counter()
for event in events:
    if event['type'] != 'jdk.ObjectAllocationSample':
        continue
    value = event['values']
    weight = value.get('weight', 0)
    total += weight
    frames = (value.get('stackTrace') or {}).get('frames', [])
    methods = [(f['method']['type']['name'], f['method']['name']) for f in frames]
    if ('org/hft/orders/OrderLifecycleTracker', 'copy') in methods:
        tracker_copy += weight
        if any(owner == 'org/hft/orders/ExecutionJournal' for owner, name in methods):
            journal_copy += weight
    for frame in frames:
        method = frame['method']
        if method['type']['name'].startswith('org/hft/'):
            sites[f"{method['type']['name']}.{method['name']}:{frame['lineNumber']}"] += weight
            break
print(json.dumps(dict(total_sample_weight=total, tracker_copy_inclusive_weight=tracker_copy,
                      journal_within_tracker_copy_weight=journal_copy, first_sites=sites.most_common(15),
                      caveat='Whole-recording sampled weights include warmup/oracle; not exact measured bytes.'), indent=2))
