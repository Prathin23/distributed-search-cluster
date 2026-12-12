"""Stop node 2, check replica reads from node 3 and restore the original topology."""
import argparse
import json
from pathlib import Path
import subprocess
import time

from benchmark import QUERIES
from client import Client, verify

ROOT = Path(__file__).resolve().parents[1]


def wait_ready():
    for _ in range(90):
        try:
            return verify()
        except (OSError, RuntimeError):
            time.sleep(1)
    raise RuntimeError("Three matching nodes did not become ready")


def snapshot(queries, failed=False):
    api = Client(1)
    results = {}
    replica_hits = 0
    for query in queries:
        result = api.search(query)
        routes = [(r["shard"], r["node"], r["replica"]) for r in result["routes"]]
        expected = [(1, 1, False), (2, 3 if failed else 2, failed), (3, 3, False)]
        if routes != expected:
            raise RuntimeError(f"Unexpected routes: {routes}")
        replica_hits += result["routes"][1]["candidates"]
        ids = [h["id"] for h in result["hits"]]
        if not ids or len(ids) != len(set(ids)):
            raise RuntimeError(f"Empty or duplicate hits for {query}")
        results[query] = ids
    if not replica_hits:
        raise RuntimeError("No candidates on shard 2. Load sample or benchmark data first.")
    return results


def check(stop, start, queries):
    before = verify()
    baseline = snapshot(queries)
    try:
        stop()
        if snapshot(queries, failed=True) != baseline:
            raise RuntimeError("Ranked IDs changed during failover")
    finally:
        start()
        restored = wait_ready()
    if restored != before or snapshot(queries) != baseline:
        raise RuntimeError("Counts or ranked IDs changed after restart")
    return {"documents": before["documents"], "stopped": 2, "replica_node": 3,
            "queries": len(queries), "k": 10, "identical_ranked_ids": True,
            "primary_routes_restored": True, "counts_restored": True}


def compose(action):
    subprocess.run(["docker", "compose", action, "node2"], cwd=ROOT, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--demo", action="store_true", help="Use the small example queries")
    parser.add_argument("--out", type=Path, help="Save the verification report as JSON")
    args = parser.parse_args()
    queries = ["search", "replica", "index"] if args.demo else QUERIES
    text = json.dumps(check(lambda: compose("stop"), lambda: compose("start"), queries), indent=2)
    print(text)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(text + "\n", encoding="utf-8")
