"""Summarize at JVM-fork level; repeated trials are not independent forks."""
import csv
import json
from pathlib import Path
import statistics
import sys

out = Path(sys.argv[1])
rows = list(csv.DictReader((out / 'summary.csv').open()))
windows = list(csv.DictReader((out / 'windows.csv').open()))
metrics = ['us_per_event', 'elapsed_ms', 'bytes_per_event', 'gc_count', 'gc_millis', 'compilation_millis']
result = {}
for variant in ['legacy', 'cold', 'warm']:
    first = [r for r in rows if r['variant'] == variant and r['phase'] == 'measurement' and r['index'] == '0']
    assert len(first) == 3
    result[variant] = dict(first_measurement_medians={k: statistics.median(float(r[k]) for r in first) for k in metrics})
    if variant != 'legacy':
        result[variant]['windows_first_measurement'] = []
        for start in range(0, 2048, 256):
            group = [w for w in windows if w['variant'] == variant and w['phase'] == 'measurement'
                     and w['index'] == '0' and w['from_inclusive'] == str(start)]
            result[variant]['windows_first_measurement'].append(dict(start=start,
                us_per_event=statistics.median(float(w['us_per_event']) for w in group),
                bytes_per_event=statistics.median(float(w['bytes_per_event']) for w in group)))
progress = []
for phase, count in [('prewarm', 5), ('measurement', 3)]:
    for index in range(count):
        group = [r for r in rows if r['variant'] == 'warm' and r['phase'] == phase and r['index'] == str(index)]
        progress.append(dict(phase=phase, index=index, **{k: statistics.median(float(r[k]) for r in group) for k in metrics}))
result['warm_progression_medians_across_3_forks'] = progress
result['warm_per_fork_measurement_range'] = []
for block in range(3):
    group = [r for r in rows if r['block'] == str(block) and r['variant'] == 'warm' and r['phase'] == 'measurement']
    times = [float(r['us_per_event']) for r in group]
    result['warm_per_fork_measurement_range'].append(dict(block=block, min_us=min(times), max_us=max(times),
                                                         median_us=statistics.median(times)))
with (out / 'progression.csv').open('w', newline='') as f:
    writer = csv.DictWriter(f, fieldnames=list(progress[0]))
    writer.writeheader(); writer.writerows(progress)
(out / 'analysis.json').write_text(json.dumps(result, indent=2))
print(json.dumps(result, indent=2))
