"""Prometheus text exposition, hand-rolled (a handful of series, no client library).

Served on its own loopback port, never through `tailscale serve`. Labels are
fixed vocabularies (file, result, state): never ids or content.
"""

import threading


class Metrics:
    def __init__(self):
        self.lock = threading.Lock()
        self.counters = {}

    def inc(self, name: str, value: float = 1, **labels):
        key = (name, tuple(sorted(labels.items())))
        with self.lock:
            self.counters[key] = self.counters.get(key, 0) + value

    def render(self, gauges: dict) -> str:
        """[gauges]: name -> value, or name -> {labels: value}, where labels is a `state` label's value
        or a tuple of (name, value) pairs."""
        lines = []
        with self.lock:
            counters = dict(self.counters)
        by_name = {}
        for (name, labels), value in counters.items():
            by_name.setdefault(name, []).append((labels, value))
        for name in sorted(by_name):
            lines.append(f"# TYPE {name} counter")
            for labels, value in sorted(by_name[name]):
                lines.append(f"{name}{_labels(labels)} {_num(value)}")
        for name in sorted(gauges):
            value = gauges[name]
            lines.append(f"# TYPE {name} gauge")
            if isinstance(value, dict):
                for label, v in sorted(value.items()):
                    labels = label if isinstance(label, tuple) else (("state", label),)
                    lines.append(f"{name}{_labels(labels)} {_num(v)}")
            else:
                lines.append(f"{name} {_num(value)}")
        return "\n".join(lines) + "\n"


def _labels(labels) -> str:
    if not labels:
        return ""
    return "{" + ",".join(f'{k}="{v}"' for k, v in labels) + "}"


def _num(v) -> str:
    return str(int(v)) if float(v).is_integer() else repr(float(v))
