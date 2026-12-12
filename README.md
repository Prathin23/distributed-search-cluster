# Distributed Search Cluster

A three-node full-text search engine built with Java 21 and Apache Lucene. Search from any live node, stop a primary, and watch its replica serve the same query. The project includes Docker Compose, a browser interface, and reproducible tests at 100,000 and 500,000 documents.

![Search for replica while node 2 is stopped. Node 3 serves shards 2 and 3.](docs/replica.png)

## Quick start

Install Docker with Compose v2 and Python 3.11 or newer. The Python scripts use only the standard library. Run commands from the repository root. On Windows, use `py -3` if `python` is unavailable.

```sh
docker compose up --build -d --wait
python scripts/load.py
```

Open [localhost:8081](http://localhost:8081/?q=replica) and search for **replica**. The small example contains nine original documents. For a live demonstration, run `docker compose stop node2` and repeat the search on node 1. Shard 2 should now show **Node 3 · Replica**. Run `docker compose start node2` to restore the primary.

For an automated check with all three nodes initially running, use the following command.

```sh
python scripts/failover.py --demo
```

The check compares ranked IDs before, during and after the outage, verifies the responding nodes and checks both copies' document counts after restart. It starts node 2 again even if a comparison fails.

## Measured performance

These runs used three JVMs on one Linux host over loopback, each with a 512 MiB maximum heap. Each run used a fresh index, 100 warm-up requests and 1,000 measured HTTP requests from eight clients. The workload cycles through 25 keyword queries and returns at most 10 hits. Latency includes network calls, the merge and client JSON decoding.

| Documents | Mean | p50 | p95 | p99 | Searches/s | Errors |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | 48.42 ms | 47.82 ms | 58.85 ms | 91.81 ms | 164.50 | 0 |
| 500,000 | 46.09 ms | 44.09 ms | 51.99 ms | 56.30 ms | 172.65 | 0 |

The failover test separately stopped node 2 and checked all 25 queries. Node 3 served shard 2, and the ordered top-10 IDs matched both during the outage and after recovery. The local test also checked that writes failed with one node down and searches returned HTTP 503 when both copies of a shard were offline.

These measurements describe a warm, repeated query set on one machine. They do not establish production latency or performance across hosts. See [benchmark notes and raw results](docs/benchmarks.md).

## Run the full benchmark

**On GitHub**, open **Actions → Docker benchmark → Run workflow**, select the document count and start the job. A successful job attaches the latency and failover JSON reports to the workflow run. This manual workflow downloads the public datasets on the runner. Normal pushes run the small test suite only.

**On your machine**, follow the steps below.

**Start with empty indexes.** If you used the small demo, `docker compose down -v` deletes this project's three index volumes. Use that command only when you want to discard their contents. Plain `docker compose down` keeps the indexes.

```sh
docker compose up --build -d --wait
python scripts/load.py --count 100000
python scripts/client.py
python scripts/benchmark.py --clients 8 --requests 1000 --out results/benchmark.json
python scripts/failover.py
```

Choose any count from 100000 to 500000. The first full run downloads about 75 MB and verifies both archives with SHA-256. Imports use 1,000-document batches and stable IDs. Replaying an identical dataset replaces existing records. Loading a smaller dataset does not remove older IDs. Use fresh volumes when changing sizes. The loader rejects an unexpected final document count.

### Java-only deployment

With JDK 21, Maven 3.9 and Python 3.11+, the following runs start three independent Java processes on ports 8081–8083, use temporary indexes and stop the processes on exit. Stop any running Compose cluster first.

```sh
mvn verify
python scripts/local_run.py
python scripts/local_run.py --count 100000 --out results/100000
python scripts/local_run.py --count 500000 --out results/500000
```

The first Python command runs a quick smoke test without downloading a corpus. Local JVMs and Docker use the same application JAR.

## Architecture

| Logical shard | Primary | Replica |
| --- | --- | --- |
| 1 | Node 1 · 8081 | Node 2 · 8082 |
| 2 | Node 2 · 8082 | Node 3 · 8083 |
| 3 | Node 3 · 8083 | Node 1 · 8081 |

- **Placement.** [HashRing](src/main/java/dev/search/HashRing.java) hashes each document ID with SHA-256 and uses the first 64 bits to locate the next token on a sorted ring. Each logical shard owns 256 tokens. Replicas follow the fixed placement table. An outage leaves the ring unchanged.
- **Indexing.** [Cluster](src/main/java/dev/search/Cluster.java) checks all peers, groups a batch by shard and writes both copies concurrently. [Shard](src/main/java/dev/search/Shard.java) updates by ID, commits to disk and refreshes Lucene readers before acknowledging. A successful batch has two durable copies.
- **Searching.** The receiving node requests one top-k list per shard in parallel. It retries an unavailable primary on the replica. Each shard searches analyzed title and body terms using OR and Lucene BM25. The coordinator merges by descending score and ascending ID, avoiding duplicate replica hits. Scores use shard-local term statistics, so rankings can differ from a single global index.
- **Failure behavior.** A client connected to a stopped node must use another port. A surviving node returns HTTP 503 if any shard has no available copy. The system favors complete search results over partial responses.

## HTTP API

| Method and path | Purpose |
| --- | --- |
| `GET /` | Search page with the actual route taken by each shard |
| `GET /health` | Local node ID and live document counts for both hosted indexes |
| `GET /search?q=binary%20search&k=10` | Ranked hits and shard routes. Query length is 1–256 characters. The default k is 10, with a maximum of 100. |
| `POST /bulk` | Upsert a JSON array of 1–2,000 documents, up to 8 MiB per request |

```sh
curl "http://localhost:8081/search?q=replica&k=3"
curl -H "Content-Type: application/json" --data-binary @examples/demo.json http://localhost:8081/bulk
```

Each document needs an `id`, `title`, `body` and `source`. See [demo.json](examples/demo.json). On Windows PowerShell, use `curl.exe`.

## Scope and trade-offs

This is a local systems project. Use one sequential writer and avoid concurrent changes to the same ID. The cluster has no distributed transaction log, conflict resolution or automatic repair. A mid-batch failure can leave a partial write. Restore all nodes and replay the entire failed batch before relying on the index. Rebuild from source after losing a volume. Adding physical nodes would require explicit migration and a new placement plan.

The API is unauthenticated, including the peer endpoints under `/internal/`. Ports bind to loopback on the host. Keep the service on a trusted development machine.

## Data and tests

The corpus combines DBpedia abstracts derived from Wikipedia with a preprocessed Stack Overflow sample. [Data notes](docs/data.md) document the sources, modifications and checksums. Downloaded text and Lucene indexes are excluded from Git.

Six JUnit tests cover hash placement, key movement, replica selection, durable updates, ranking ties and request validation. [GitHub Actions](.github/workflows/ci.yml) runs Maven, the local smoke test and a Docker Compose failover check using the nine-document example.
