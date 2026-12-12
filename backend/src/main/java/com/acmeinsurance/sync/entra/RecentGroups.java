package com.acmeinsurance.sync.entra;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Groups the sync made or deleted in the last hour. Graph's searches can miss a group that is only minutes old, and
 * Entra lets two groups have the same number: without this, a run soon after another would make an account a second
 * time. People can also still be listed as members of a deleted group for a while.
 */
final class RecentGroups {

    private static final Duration KEPT = Duration.ofHours(1);

    private final Map<String, Instant> made = new ConcurrentHashMap<>();
    private final Map<String, Instant> deleted = new ConcurrentHashMap<>();

    void add(final String groupId) {
        made.put(groupId, Instant.now());
    }

    void remove(final String groupId) {
        made.remove(groupId);
        deleted.put(groupId, Instant.now());
    }

    boolean isDeleted(final String groupId) {
        return deleted.containsKey(groupId);
    }

    List<String> ids() {
        final Instant oldest = Instant.now().minus(KEPT);
        made.values().removeIf(t -> t.isBefore(oldest));
        deleted.values().removeIf(t -> t.isBefore(oldest));
        return List.copyOf(made.keySet());
    }
}
