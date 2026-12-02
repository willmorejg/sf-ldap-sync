package com.acmeinsurance.directory.auth;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A signed-in user. The tokens stay here, on the server; the browser only holds
 * the random session ID in an HttpOnly cookie.
 */
public final class Session {

    /** What the latest tokens say, replaced as a whole so a reader never sees half of a refresh. */
    private record SignedIn(String username, String name, Set<String> permissions, String accessToken,
                            Instant accessExpires, String refreshToken) {

        static final SignedIn NONE = new SignedIn(null, null, Set.of(), null, null, null);
    }

    private final String id;
    private final Instant created;
    private final AtomicReference<SignedIn> signedIn = new AtomicReference<>(SignedIn.NONE);
    private volatile Instant lastSeen;

    public Session(final String id, final Instant created) {
        this.id = id;
        this.created = created;
        this.lastSeen = created;
    }

    /**
     * Replaces the tokens and what they say about the user (after sign-in or a refresh).
     * A null refresh token keeps the one held (a refresh need not rotate it).
     */
    public void update(final String user, final String displayName, final Set<String> granted,
                       final String access, final Instant expires, final String refresh) {
        final Set<String> permissions = Set.copyOf(granted);
        signedIn.updateAndGet(old -> new SignedIn(user, displayName, permissions, access, expires,
                refresh != null ? refresh : old.refreshToken()));
    }

    public String id() {
        return id;
    }

    public Instant created() {
        return created;
    }

    public String username() {
        return signedIn.get().username();
    }

    public String name() {
        return signedIn.get().name();
    }

    public Set<String> permissions() {
        return signedIn.get().permissions();
    }

    public boolean can(final String permission) {
        return signedIn.get().permissions().contains(permission);
    }

    public String accessToken() {
        return signedIn.get().accessToken();
    }

    public Instant accessExpires() {
        return signedIn.get().accessExpires();
    }

    public String refreshToken() {
        return signedIn.get().refreshToken();
    }

    public Instant lastSeen() {
        return lastSeen;
    }

    public void touch(final Instant now) {
        this.lastSeen = now;
    }
}
