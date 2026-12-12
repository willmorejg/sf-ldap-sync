package com.acmeinsurance.sync.entra;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.acmeinsurance.sync.entra.EntraPeople.Person;

/**
 * The people the sync wrote in the last quarter of an hour, as it left them. For a while after a write, Graph can
 * still answer without the person, the grant or the change; a file dropped again soon after would then miss a grant
 * it has to take away. What the sync wrote is the better answer: nobody else changes what a source owns.
 */
final class RecentPeople {

    private static final Duration KEPT = Duration.ofMinutes(15);

    private record Written(Person person, Instant at) {
    }

    private final Map<String, Written> byId = new ConcurrentHashMap<>();

    void add(final Person x) {
        byId.put(x.id(), new Written(x, Instant.now()));
    }

    void remove(final Person x) {
        byId.remove(x.id());
    }

    /** The person as the sync left them, or null when it has not written them lately. */
    Person get(final String id) {
        final Written w = byId.get(id);
        return w == null || w.at().isBefore(Instant.now().minus(KEPT)) ? null : w.person();
    }

    List<Person> all() {
        final Instant oldest = Instant.now().minus(KEPT);
        byId.values().removeIf(w -> w.at().isBefore(oldest));
        return byId.values().stream().map(Written::person).toList();
    }
}
