# Search and failover measurements

## Environment and workload

- Linux x86-64, AMD EPYC 9V74 host, 9 logical CPUs visible, approximately 9.7 GiB RAM visible.
- Eclipse Temurin 21.0.13.1, Apache Lucene 9.12.3, Python 3.12.
- Three separate Java processes on loopback, each with a maximum heap of 512 MiB. The client ran on the same host. Resources were shared and CPU affinity was unrestricted.
- Fresh temporary Lucene indexes at each size. Every input ID has one primary and one replica. The [corpus notes](data.md) describe sampling and preprocessing.
- Eight Python worker threads, one persistent HTTP connection per worker to node 1. Each worker submits the next request when its preceding one finishes. There is no artificial delay.
- A fixed [list of 25 queries](../scripts/benchmark.py) runs four warm-up cycles and 40 measured cycles. The response includes ranked hits, source names, scores, IDs and routes. No result cache is implemented in the application.

## Results

| Documents | Mean | p50 | p95 | p99 | Searches/s | Errors |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | 48.42 ms | 47.82 ms | 58.85 ms | 91.81 ms | 164.50 | 0 |
| 500,000 | 46.09 ms | 44.09 ms | 51.99 ms | 56.30 ms | 172.65 | 0 |

| Documents | Node 1 primary | Node 2 primary | Node 3 primary | Raw reports |
| ---: | ---: | ---: | ---: | --- |
| 100,000 | 33,410 | 32,892 | 33,698 | [Latency](runs/100000/benchmark.json) · [Failover](runs/100000/failover.json) |
| 500,000 | 165,975 | 165,323 | 168,702 | [Latency](runs/500000/benchmark.json) · [Failover](runs/500000/failover.json) |

The client starts a monotonic timer just before each HTTP search and stops after decoding the response. This includes request construction, transport, shard execution, score merging and JSON decoding. It excludes time waiting for a free client worker. Percentiles use nearest rank. Throughput divides successful requests by total elapsed time for the measured phase. Timeouts, empty results and unexpected routes count as errors and cause a nonzero exit.

The two rows are individual runs. Small differences can arise from host contention, connection reuse, filesystem caching and JVM warm-up. The measurements are end-to-end observations and cannot isolate Lucene execution time. No Docker or cross-machine performance measurements are included.

## Failure test

1. Verify the three node identities, per-shard replica counts and total unique IDs. Record ranked IDs for all 25 queries.
2. Terminate node 2. Repeat all queries through node 1 and verify that shard 2 is served from node 3. Require the same ordered IDs for every query.
3. Restart node 2 using its existing index directory and verify original counts, routing and ranked IDs.
4. In the local runner, stop node 2 again and expect HTTP 503 on a bulk write. Stop node 3 and expect HTTP 503 on search because shard 2 has lost both copies.

This checks a stopped process with persistent storage. It does not test disk corruption, network partitions, recovery from a lost volume or writes interrupted mid-commit.

## Reproduce

Run from the repository root with JDK 21, Maven 3.9 and Python 3.11 or newer. Ports 8081–8083 must be free. New measurements go under the ignored `results/` directory.

```sh
mvn verify
python scripts/local_run.py --count 100000 --clients 8 --out results/100000
python scripts/local_run.py --count 500000 --clients 8 --out results/500000
```

Use the [Compose instructions](../README.md#run-the-full-benchmark) for a container run. The Docker test stops and restarts node 2. The extra two-node outage check runs only in the temporary local cluster.
