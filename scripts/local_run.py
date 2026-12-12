"""End-to-end test in three local JVMs using temporary, isolated index directories."""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile

from benchmark import QUERIES
from client import Client, verify
from failover import ROOT, check, wait_ready


def run(work, count, out, clients):
    children = {}
    jar = ROOT / "target" / "search.jar"
    if not jar.exists():
        raise SystemExit("Build with mvn package first")
    # Use one immutable build for all peers, even if Maven runs during a benchmark.
    shutil.copytree(jar.parent / "lib", work / "lib")
    jar = Path(shutil.copy2(jar, work))
    for port in (8081, 8082, 8083):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind(("127.0.0.1", port))

    def start(i):
        env = dict(os.environ, NODE_ID=str(i), DATA_DIR=str(work / str(i)),
                   PORT=str(8080 + i), BIND="127.0.0.1",
                   PEERS="http://127.0.0.1:8081,http://127.0.0.1:8082,http://127.0.0.1:8083")
        children[i] = subprocess.Popen(["java", "-Xmx512m", "-jar", str(jar)], env=env)

    def stop(i):
        child = children.pop(i)
        child.terminate()
        try:
            child.wait(timeout=10)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()

    def script(name, *args):
        subprocess.run([sys.executable, str(ROOT / "scripts" / name), *args], check=True)

    try:
        for i in (1, 2, 3):
            start(i)
        wait_ready()
        api = Client()
        api.request("/search?q=invalid&k=0", expected=400)
        api.request("/bulk", [{"id": "missing-fields"}], expected=400)
        if count:
            script("load.py", "--count", str(count))
            script("benchmark.py", "--clients", str(clients), "--out", str(out / "benchmark.json"))
            queries = QUERIES
        else:
            script("load.py")
            original = verify()
            script("load.py")
            if verify() != original:
                raise RuntimeError("Replaying a batch changed document counts")
            queries = ["search", "replica", "index"]
        result = check(lambda: stop(2), lambda: start(2), queries)
        stop(2)
        api = Client()  # The initial connection can expire during a long import.
        api.request("/bulk", [{"id": "x", "title": "x", "source": "test", "body": ""}], expected=503)
        stop(3)
        api.search("search", expected=503)
        result.update(write_rejected_during_outage=True, two_node_outage_http=503)
        text = json.dumps(result, indent=2)
        print(text)
        if count:
            (out / "failover.json").write_text(text + "\n", encoding="utf-8")
    finally:
        for i in list(children):
            stop(i)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--count", type=int, help="Omit for a quick offline smoke test")
    parser.add_argument("--clients", type=int, default=8)
    parser.add_argument("--out", type=Path, default=ROOT / "results")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        run(Path(temp), args.count, args.out, args.clients)
