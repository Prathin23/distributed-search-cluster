"""Small HTTP client shared by the loader, benchmark and integration checks."""
import http.client
import json
from urllib.parse import urlencode


class Client:
    def __init__(self, node=1):
        self.conn = http.client.HTTPConnection("127.0.0.1", 8080 + node, timeout=65)

    def request(self, path, data=None, expected=200):
        body = None if data is None else json.dumps(data, ensure_ascii=False).encode()
        self.conn.request("GET" if body is None else "POST", path, body,
                          {"Content-Type": "application/json"})
        response = self.conn.getresponse()
        raw = response.read()
        if response.status != expected:
            raise RuntimeError(f"{path}: HTTP {response.status} {raw[:300]!r}")
        return json.loads(raw)

    def search(self, query, k=10, expected=200):
        return self.request("/search?" + urlencode({"q": query, "k": k}), expected=expected)


def verify(expected=None):
    """Check both copies of every shard, counting each logical document once."""
    nodes = {i: Client(i).request("/health") for i in range(1, 4)}
    counts = {}
    for i in nodes:
        replica = i % 3 + 1
        primary_count = nodes[i]["counts"][str(i)]
        if nodes[i]["node"] != i or primary_count != nodes[replica]["counts"][str(i)]:
            raise RuntimeError(f"Unexpected node identity or count mismatch for shard {i}")
        counts[i] = primary_count
    total = sum(counts.values())
    if expected is not None and expected != total:
        raise RuntimeError(f"Expected {expected}, found {total}. Use fresh volumes for a new dataset.")
    return {"documents": total, "primary_counts": counts, "physical_copies": total * 2}


if __name__ == "__main__":
    print(json.dumps(verify(), indent=2))
