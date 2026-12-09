"""Thread-safe, bounded, timestamped event log with CSV/JSON export."""
from __future__ import annotations

import csv
import json
import threading
import time
from collections import deque
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from typing import Callable, List, Optional


@dataclass
class Event:
    t: float
    source: str
    kind: str
    detail: str

    @property
    def iso(self) -> str:
        return datetime.fromtimestamp(self.t, tz=timezone.utc).isoformat(timespec="milliseconds")


class EventLog:
    def __init__(self, capacity: int = 20000, echo: Optional[Callable[[Event], None]] = None):
        self._lock = threading.Lock()
        self._events: deque = deque(maxlen=capacity)
        self.echo = echo

    def add(self, source: str, kind: str, detail: str = "") -> Event:
        e = Event(time.time(), source, kind, detail)
        with self._lock:
            self._events.append(e)
        if self.echo:
            self.echo(e)
        return e

    def snapshot(self, source: Optional[str] = None, kind: Optional[str] = None) -> List[Event]:
        with self._lock:
            evs = list(self._events)
        return [e for e in evs if (source is None or e.source == source) and (kind is None or e.kind == kind)]

    def export_csv(self, path: str) -> int:
        evs = self.snapshot()
        with open(path, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["utc", "source", "kind", "detail"])
            for e in evs:
                w.writerow([e.iso, e.source, e.kind, e.detail])
        return len(evs)

    def export_json(self, path: str) -> int:
        evs = self.snapshot()
        with open(path, "w", encoding="utf-8") as f:
            json.dump([dict(asdict(e), utc=e.iso) for e in evs], f, indent=1)
        return len(evs)
