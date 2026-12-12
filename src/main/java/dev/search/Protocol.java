package dev.search;

import java.util.List;
import java.util.Map;

final class Protocol {
    static final int SIZE = 3;
    static final HashRing RING = new HashRing(SIZE);

    static int replica(int shard) {
        return shard % SIZE + 1;
    }

    record Item(String id, String title, String body, String source) {
        void validate() {
            if (id == null || !id.matches("[A-Za-z0-9_.:/-]{1,200}")
                    || title == null || title.isBlank() || title.length() > 512
                    || body == null || body.length() > 100_000
                    || source == null || source.isBlank() || source.length() > 80) {
                throw new IllegalArgumentException("Invalid id, title, body or source");
            }
        }
    }

    record QuerySpec(int shard, String q, int k) {
        void validate() {
            if (shard < 1 || shard > SIZE || k < 1 || k > 100
                    || q == null || q.isBlank() || q.length() > 256) {
                throw new IllegalArgumentException("Use 1–256 query characters and k between 1 and 100");
            }
        }
    }

    record Hit(String id, String title, String source, float score) {}
    record Part(int shard, int node, boolean replica, List<Hit> hits) {}
    record Route(int shard, int node, boolean replica, int candidates) {}
    record Results(List<Hit> hits, List<Route> routes) {}
    record Status(int node, Map<Integer, Integer> counts) {}
}
