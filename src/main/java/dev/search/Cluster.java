package dev.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static dev.search.Protocol.*;

final class Cluster implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofMillis(600)).build();
    private final Map<Integer, Shard> local = new TreeMap<>();
    private final int node;
    private final List<String> peers;

    Cluster(int node, List<String> peers, Path data) throws IOException {
        if (node < 1 || node > SIZE || peers.size() != SIZE || new HashSet<>(peers).size() != SIZE)
            throw new IllegalArgumentException("Set NODE_ID=1, 2 or 3 and three distinct PEERS");
        this.node = node;
        this.peers = List.copyOf(peers);
        for (int s = 1; s <= SIZE; s++) {
            if (s == node || replica(s) == node)
                local.put(s, new Shard(data.resolve("shard-" + s)));
        }
    }

    Status status() throws IOException {
        Map<Integer, Integer> counts = new TreeMap<>();
        for (var entry : local.entrySet()) counts.put(entry.getKey(), entry.getValue().count());
        return new Status(node, counts);
    }

    private Shard requireLocal(int shard) {
        if (!local.containsKey(shard)) throw new IllegalArgumentException("Shard is not local");
        return local.get(shard);
    }

    void writeLocal(int shard, List<Item> items) throws IOException {
        var index = requireLocal(shard);
        if (items.stream().anyMatch(i -> RING.owner(i.id()) != shard))
            throw new IllegalArgumentException("Incorrect shard");
        index.upsert(items);
    }

    void bulk(List<Item> items) throws IOException, InterruptedException {
        Map<Integer, List<Item>> batches = new TreeMap<>();
        for (var item : items)
            batches.computeIfAbsent(RING.owner(item.id()), unused -> new ArrayList<>()).add(item);

        // Avoid starting a batch while a peer is already down. This isn't two-phase commit.
        parallel(IntStream.rangeClosed(1, SIZE).mapToObj(peer -> (Callable<Integer>) () -> {
            if (peer != node && request(peer, "/health", null, Status.class, 3).node() != peer)
                throw new IOException("Unexpected peer identity");
            return peer;
        }).toList());

        List<Callable<Integer>> tasks = new ArrayList<>();
        for (var entry : batches.entrySet()) {
            int shard = entry.getKey();
            var batch = entry.getValue();
            for (int dest : List.of(shard, replica(shard))) {
                tasks.add(() -> {
                    if (dest == node) writeLocal(shard, batch);
                    else request(dest, "/internal/index?shard=" + shard, batch, Map.class, 45);
                    return dest;
                });
            }
        }
        parallel(tasks);
    }

    Part readLocal(QuerySpec spec) throws IOException {
        var hits = requireLocal(spec.shard()).search(spec.q(), spec.k());
        return new Part(spec.shard(), node, node != spec.shard(), hits);
    }

    private Part read(int dest, QuerySpec spec) throws IOException, InterruptedException {
        if (dest == node) return readLocal(spec);
        Part part = request(dest, "/internal/search", spec, Part.class, 3);
        if (part.shard() != spec.shard() || part.node() != dest)
            throw new IOException("Unexpected shard response");
        return part;
    }

    private Part readWithFallback(QuerySpec spec) throws IOException, InterruptedException {
        try {
            return read(spec.shard(), spec);
        } catch (IOException primaryFailed) {
            try {
                return read(replica(spec.shard()), spec);
            } catch (IOException replicaFailed) {
                throw new IOException("Both copies of shard " + spec.shard() + " unavailable", replicaFailed);
            }
        }
    }

    Results search(String q, int k) throws IOException, InterruptedException {
        new QuerySpec(1, q, k).validate();
        var tasks = IntStream.rangeClosed(1, SIZE)
                .mapToObj(s -> (Callable<Part>) () -> readWithFallback(new QuerySpec(s, q, k))).toList();
        var parts = parallel(tasks);
        var order = Comparator.comparingDouble(Hit::score).reversed().thenComparing(Hit::id);
        var hits = parts.stream().flatMap(p -> p.hits().stream()).sorted(order).limit(k).toList();
        var routes = parts.stream().map(p ->
                new Route(p.shard(), p.node(), p.replica(), p.hits().size())).toList();
        return new Results(hits, routes);
    }

    private <T> List<T> parallel(List<Callable<T>> tasks) throws InterruptedException, IOException {
        List<T> results = new ArrayList<>();
        for (var future : workers.invokeAll(tasks)) {
            try {
                results.add(future.get());
            } catch (ExecutionException e) {
                throw new IOException("Peer or local index unavailable", e.getCause());
            }
        }
        return results;
    }

    private <T> T request(int dest, String path, Object body, Class<T> type, int seconds)
            throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(peers.get(dest - 1) + path))
                .timeout(Duration.ofSeconds(seconds));
        if (body != null) builder.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)));
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("Peer HTTP " + response.statusCode());
        return JSON.readValue(response.body(), type);
    }

    @Override public void close() throws IOException {
        workers.close();
        http.close();
        for (var shard : local.values()) shard.close();
    }
}
