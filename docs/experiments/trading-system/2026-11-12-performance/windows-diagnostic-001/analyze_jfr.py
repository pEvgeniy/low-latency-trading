"""Read `jfr print --json --events jdk.GCPhasePause,jdk.ObjectAllocationSample FILE` output.
Allocation samples are statistical weighted estimates, not exact allocated byte counts.
"""
import collections
import json
from pathlib import Path
import sys


def main():
    events = json.loads(Path(sys.argv[1]).read_text())["recording"]["events"]
    allocations = collections.Counter()
    sites = collections.Counter()
    pauses = []
    for event in events:
        value = event["values"]
        if event["type"] == "jdk.ObjectAllocationSample":
            klass = value.get("objectClass", {}).get("name", "unknown")
            allocations[klass] += value.get("weight", 0)
            for frame in (value.get("stackTrace") or {}).get("frames", []):
                method = frame.get("method", {})
                owner = (method.get("type") or {}).get("name", "")
                if owner.startswith(("org.hft.", "org/hft/")):
                    sites[f"{owner}.{method.get('name')}:{frame.get('lineNumber')}"] += value.get("weight", 0)
                    break
        elif event["type"] == "jdk.GCPhasePause":
            pauses.append(value["duration"])
    print(json.dumps({"allocation_sample_weight_by_class": allocations.most_common(20),
                      "allocation_sample_weight_by_first_business_frame": sites.most_common(20),
                      "gc_phase_pause_durations_ISO8601": pauses,
                      "caveat": "JFR profile diagnostics; allocation weights sampled; GCPhasePause events may be nested"}, indent=2))


if __name__ == "__main__":
    main()
