"""Time complete HTTP searches, including fan-out, merge, transfer and JSON decoding."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import json
import math
from pathlib import Path
import statistics
import threading
import time

from client import Client, verify

QUERIES = [
    "computer science", "university london", "software company", "football team",
    "national park", "world history", "united states", "north america", "city council",
    "music album", "french film", "public school", "river valley", "new york", "south africa",
    "database connection", "array list", "string format", "null pointer", "function return",
    "thread pool", "binary search", "network server", "file path", "object class",
]
clients = threading.local()


def measure(i):
    if not hasattr(clients, "api"):
        clients.api = Client()
    q = QUERIES[i % len(QUERIES)]
    start = time.perf_counter_ns()
    try:
        result = clients.api.search(q)
        elapsed = (time.perf_counter_ns() - start) / 1e6
        if not result["hits"]:
            return "empty result"
        if len(result["routes"]) != 3 or any(r["replica"] for r in result["routes"]):
            return "unexpected route"
        return elapsed
    except Exception as exc:
        clients.api = Client()
        return type(exc).__name__


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--requests", type=int, default=1000)
    parser.add_argument("--warmup", type=int, default=100)
    parser.add_argument("--clients", type=int, default=8)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    if args.requests < 1 or args.warmup < 0 or not 1 <= args.clients <= 128:
        parser.error("Use positive requests, nonnegative warmup and 1–128 clients")
    report = verify()
    with ThreadPoolExecutor(max_workers=args.clients) as pool:
        warm = list(pool.map(measure, range(args.warmup)))
        if any(isinstance(t, str) for t in warm):
            raise RuntimeError("Warm-up failed. Load the full dataset and check all three nodes.")
        start = time.perf_counter()
        values = list(pool.map(measure, range(args.requests)))
        duration = time.perf_counter() - start
    ok = sorted(v for v in values if isinstance(v, float))
    errors = Counter(v for v in values if isinstance(v, str))
    report.update(clients=args.clients, warmup=args.warmup, requests=args.requests, k=10,
                  successful=len(ok), errors=dict(errors), query_count=len(QUERIES),
                  successful_per_second=round(len(ok) / duration, 2))
    if ok:
        report["latency_ms"] = {"mean": round(statistics.mean(ok), 3)}
        for p in (50, 95, 99):
            report["latency_ms"][f"p{p}"] = round(ok[math.ceil(p / 100 * len(ok)) - 1], 3)
    text = json.dumps(report, indent=2)
    print(text)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(text + "\n", encoding="utf-8")
    if errors:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
