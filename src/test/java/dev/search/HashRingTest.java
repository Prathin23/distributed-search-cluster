package dev.search;

import org.junit.jupiter.api.Test;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class HashRingTest {
    @Test void routingIsStableAndBalanced() {
        var ring = new HashRing(3);
        var restarted = new HashRing(3);
        int[] counts = new int[4];
        for (int i = 0; i < 30000; i++) {
            var key = "wiki:" + i;
            int shard = ring.owner(key);
            counts[shard]++;
            assertEquals(shard, restarted.owner(key));
        }
        for (int i = 1; i <= 3; i++)
            assertTrue(counts[i] > 8500 && counts[i] < 11500, "Unexpected skew on " + i);
    }

    @Test void addingShardOnlyMovesKeysToNewShard() {
        var original = new HashRing(3);
        var extended = new HashRing(4);
        long moved = IntStream.range(0, 10000).mapToObj(i -> "key:" + i)
                .filter(key -> original.owner(key) != extended.owner(key))
                .peek(key -> assertEquals(4, extended.owner(key))).count();
        assertTrue(moved > 1800 && moved < 3200);
    }

    @Test void everyReplicaLivesOnAnotherNode() {
        assertEquals(2, Protocol.replica(1));
        assertEquals(3, Protocol.replica(2));
        assertEquals(1, Protocol.replica(3));
    }
}
