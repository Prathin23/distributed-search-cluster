package dev.search;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.NavigableMap;
import java.util.TreeMap;

/** Stable IDs map to logical shards. An outage never changes the ring. */
final class HashRing {
    private static final int VIRTUAL_NODES = 256;
    private final NavigableMap<Long, Integer> tokens = new TreeMap<>();

    HashRing(int shards) {
        if (shards < 1) throw new IllegalArgumentException("At least one shard is required");
        for (int shard = 1; shard <= shards; shard++) {
            for (int i = 0; i < VIRTUAL_NODES; i++) {
                tokens.put(hash("shard-" + shard + "/" + i), shard);
            }
        }
    }

    int owner(String id) {
        var entry = tokens.ceilingEntry(hash(id));
        return (entry == null ? tokens.firstEntry() : entry).getValue();
    }

    private static long hash(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return ByteBuffer.wrap(digest.digest(value.getBytes(StandardCharsets.UTF_8))).getLong();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
