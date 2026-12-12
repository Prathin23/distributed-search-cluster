package dev.search;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;

import static dev.search.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class ShardTest {
    @TempDir Path path;

    @Test void upsertsReplaceOldTermsAndSurviveRestart() throws Exception {
        try (var index = new Shard(path)) {
            var original = new Item("x", "Alpha", "old", "test");
            index.upsert(List.of(original, original));
            assertEquals(1, index.count());
            index.upsert(List.of(new Item("x", "Beta", "new", "test")));
            assertTrue(index.search("old", 5).isEmpty());
        }
        try (var reopened = new Shard(path)) {
            assertEquals(1, reopened.count());
            assertEquals("Beta", reopened.search("NEW", 5).getFirst().title());
        }
    }

    @Test void topKUsesDeterministicIdForTies() throws Exception {
        try (var index = new Shard(path)) {
            index.upsert(List.of("c", "a", "b").stream()
                    .map(id -> new Item(id, "Same title", "same body", "test")).toList());
            assertEquals(List.of("a", "b"),
                    index.search("title", 2).stream().map(Hit::id).toList());
            assertTrue(index.search("?!", 5).isEmpty());
        }
    }

    @Test void rejectInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec(1, "  ", 1).validate());
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec(1, "query", 101).validate());
        assertThrows(IllegalArgumentException.class, () -> new Item("", "t", "b", "s").validate());
    }
}
