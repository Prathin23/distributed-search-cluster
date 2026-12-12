package dev.search;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;

import static dev.search.Cluster.JSON;
import static dev.search.Protocol.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Node {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Cluster cluster;

    private Node(Cluster cluster) {
        this.cluster = cluster;
    }

    public static void main(String[] args) throws IOException {
        var env = System.getenv();
        int id = Integer.parseInt(env.getOrDefault("NODE_ID", "1"));
        int port = Integer.parseInt(env.getOrDefault("PORT", String.valueOf(8080 + id)));
        var peers = List.of(env.getOrDefault("PEERS",
                "http://127.0.0.1:8081,http://127.0.0.1:8082,http://127.0.0.1:8083").split(","));
        var data = Path.of(env.getOrDefault("DATA_DIR", "data/node" + id));
        var cluster = new Cluster(id, peers, data);
        var server = HttpServer.create(new InetSocketAddress(env.getOrDefault("BIND", "127.0.0.1"), port), 128);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", new Node(cluster)::handle);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            try { cluster.close(); } catch (IOException e) { e.printStackTrace(); }
        }));
        server.start();
        System.out.printf("Node %d ready on port %d, indexes in %s%n", id, port, data);
    }

    private static Map<String, String> params(HttpExchange exchange) {
        var result = new HashMap<String, String>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) for (String pair : raw.split("&")) {
            var kv = pair.split("=", 2);
            if (kv.length == 2) result.put(kv[0], URLDecoder.decode(kv[1], UTF_8));
        }
        return result;
    }

    private static <T> T body(HttpExchange exchange, Class<T> type) throws IOException {
        var bytes = exchange.getRequestBody().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Limit is 8 MiB");
        var value = JSON.readValue(bytes, type);
        if (value == null) throw new IllegalArgumentException("JSON body required");
        return value;
    }

    private static List<Item> batch(HttpExchange exchange) throws IOException {
        Item[] items = body(exchange, Item[].class);
        if (items.length < 1 || items.length > 2000)
            throw new IllegalArgumentException("Send 1–2000 items");
        for (Item item : items) {
            if (item == null) throw new IllegalArgumentException("Null item");
            item.validate();
        }
        return List.of(items);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if ("GET".equals(exchange.getRequestMethod()) && "/".equals(exchange.getRequestURI().getPath())) {
                try (var page = Node.class.getResourceAsStream("/index.html")) {
                    byte[] html = Objects.requireNonNull(page).readAllBytes();
                    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    exchange.sendResponseHeaders(200, html.length);
                    exchange.getResponseBody().write(html);
                }
                return;
            }
            int status = 200;
            Object result;
            try {
                var params = params(exchange);
                String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
                result = switch (route) {
                    case "GET /health" -> cluster.status();
                    case "GET /search" -> cluster.search(params.get("q"),
                            Integer.parseInt(params.getOrDefault("k", "10")));
                    case "POST /bulk", "POST /internal/index" -> {
                        var items = batch(exchange);
                        if (route.equals("POST /bulk")) cluster.bulk(items);
                        else cluster.writeLocal(Integer.parseInt(params.get("shard")), items);
                        yield Map.of("accepted", items.size());
                    }
                    case "POST /internal/search" -> {
                        var spec = body(exchange, QuerySpec.class);
                        spec.validate();
                        yield cluster.readLocal(spec);
                    }
                    default -> {
                        status = 404;
                        yield Map.of("error", "Use GET /health, GET /search or POST /bulk");
                    }
                };
            } catch (IllegalArgumentException | JsonProcessingException e) {
                status = 400;
                result = Map.of("error", e instanceof JsonProcessingException ? "Invalid JSON" : e.getMessage());
            } catch (IOException | InterruptedException e) {
                status = 503;
                result = Map.of("error", "Cluster unavailable. Check nodes and retry the full request.");
                System.err.println(e + " " + e.getCause());
            } catch (RuntimeException e) {
                e.printStackTrace();
                status = 500;
                result = Map.of("error", "Internal error");
            }
            byte[] bytes = JSON.writeValueAsBytes(result);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
