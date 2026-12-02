package com.acmeinsurance.directory.db;

import static com.acmeinsurance.common.Constants.PARAM_ACTION;
import static com.acmeinsurance.common.Constants.PARAM_ACTOR;
import static com.acmeinsurance.common.Constants.PARAM_FROM;
import static com.acmeinsurance.common.Constants.PARAM_LIMIT;
import static com.acmeinsurance.common.Constants.PARAM_Q;
import static com.acmeinsurance.common.Constants.PARAM_TO;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.camel.Header;

import com.acmeinsurance.common.web.ApiException;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;

/**
 * Who changed what through this app. Records attribute names, never values, so
 * passwords and personal data stay out of it. The directory itself also records
 * modifiersName (always svc-directory for changes made here).
 */
@ApplicationScoped
@Named("audit")
public class AuditLog {

    private static final String INSERT =
            "INSERT INTO audit_log (at, actor, action, kind, dn, details) VALUES (?, ?, ?, ?, ?, ?)";
    private static final String SELECT = "SELECT id, at, actor, action, kind, dn, details FROM audit_log";
    private static final String MATCHES = "(lower(actor) LIKE ? OR lower(dn) LIKE ? OR lower(action) LIKE ?)";
    private static final String ACTOR_IS = "lower(actor) = ?";
    private static final String ACTION_IS = "action = ?";
    /*
     * at holds Instant.toString() (UTC, fraction of a second only when there is one), so it sorts as text
     * except within a second. Comparing with whole seconds, "uuuu-MM-ddTHH:mm:ss" without a zone, avoids that:
     * the prefix sorts before every value that starts with it. That keeps the at index usable.
     */
    private static final String AT_FROM = "at >= ?";
    private static final String AT_BEFORE = "at < ?";
    private static final DateTimeFormatter SECONDS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final String WHERE = " WHERE ";
    private static final String AND = " AND ";
    private static final String NEWEST_FIRST = " ORDER BY id DESC LIMIT ?";
    private static final String LIKE_ANY = "%";
    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 1000;
    /** Column names, which are also the JSON fields of an audit record. */
    private static final String COLUMN_ID = "id";
    private static final String COLUMN_AT = "at";
    private static final String COLUMN_ACTOR = "actor";
    private static final String COLUMN_ACTION = "action";
    private static final String COLUMN_KIND = "kind";
    private static final String COLUMN_DN = "dn";
    private static final String COLUMN_DETAILS = "details";

    private final Database db;

    public AuditLog(final Database db) {
        this.db = db;
    }

    public void log(final String actor, final String action, final String kind, final String dn,
                    final String details) {
        logAt(Instant.now(), actor, action, kind, dn, details);
    }

    /** As {@link #log(String, String, String, String, String)}, at a given time (for tests). */
    synchronized void logAt(final Instant at, final String actor, final String action, final String kind,
                            final String dn, final String details) {
        try (Connection c = db.connect();
             PreparedStatement s = c.prepareStatement(INSERT)) {
            s.setString(1, at.toString());
            s.setString(2, actor);
            s.setString(3, action);
            s.setString(4, kind);
            s.setString(5, dn);
            s.setString(6, details);
            s.executeUpdate();
        } catch (final SQLException e) {
            throw new IllegalStateException("audit log write failed: " + e.getMessage(), e);
        }
    }

    /**
     * The newest records matching every filter given; a null or blank filter is not applied.
     *
     * @param q      matches actor, DN or action (substring, any case)
     * @param actor  the user name that made the change (whole name, any case)
     * @param action the action (create, update, delete, lock, unlock, password-reset)
     * @param from   ISO-8601 instant: records at or after it (to the second)
     * @param to     ISO-8601 instant: records before it (to the second)
     * @param limit  how many, newest first (default 200, at most 1000)
     */
    public List<Map<String, Object>> recent(@Header(PARAM_Q) final String q, @Header(PARAM_ACTOR) final String actor,
                                            @Header(PARAM_ACTION) final String action,
                                            @Header(PARAM_FROM) final String from, @Header(PARAM_TO) final String to,
                                            @Header(PARAM_LIMIT) final Integer limit) throws SQLException {
        final Instant start = instant(PARAM_FROM, from);
        final Instant end = instant(PARAM_TO, to);
        if (start != null && end != null && !start.isBefore(end)) {
            throw ApiException.badRequest("from must be before to.");
        }
        final List<String> where = new ArrayList<>();
        final List<String> args = new ArrayList<>();
        if (present(q)) {
            final String like = LIKE_ANY + q.trim().toLowerCase(Locale.ROOT) + LIKE_ANY;
            where.add(MATCHES);
            args.addAll(List.of(like, like, like));
        }
        if (present(actor)) {
            where.add(ACTOR_IS);
            args.add(actor.trim().toLowerCase(Locale.ROOT));
        }
        if (present(action)) {
            where.add(ACTION_IS);
            args.add(action.trim());
        }
        if (start != null) {
            where.add(AT_FROM);
            args.add(SECONDS.format(start.truncatedTo(ChronoUnit.SECONDS)));
        }
        if (end != null) {
            where.add(AT_BEFORE);
            args.add(SECONDS.format(end.truncatedTo(ChronoUnit.SECONDS)));
        }
        final String sql = SELECT + (where.isEmpty() ? "" : WHERE + String.join(AND, where)) + NEWEST_FIRST;
        // sql is built only from the constant clauses above; every value given is a bound ? parameter.
        try (Connection c = db.connect(); PreparedStatement s = c.prepareStatement(sql)) { // NOSONAR java:S2077
            int i = 1;
            for (final String a : args) {
                s.setString(i++, a);
            }
            s.setInt(i, Math.clamp(limit == null ? DEFAULT_LIMIT : limit, 1, MAX_LIMIT));
            final List<Map<String, Object>> out = new ArrayList<>();
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    final Map<String, Object> m = new LinkedHashMap<>();
                    m.put(COLUMN_ID, r.getLong(COLUMN_ID));
                    m.put(COLUMN_AT, r.getString(COLUMN_AT));
                    m.put(COLUMN_ACTOR, r.getString(COLUMN_ACTOR));
                    m.put(COLUMN_ACTION, r.getString(COLUMN_ACTION));
                    m.put(COLUMN_KIND, r.getString(COLUMN_KIND));
                    m.put(COLUMN_DN, r.getString(COLUMN_DN));
                    m.put(COLUMN_DETAILS, r.getString(COLUMN_DETAILS));
                    out.add(m);
                }
            }
            return out;
        }
    }

    private static boolean present(final String s) {
        return s != null && !s.isBlank();
    }

    private static Instant instant(final String name, final String value) {
        if (!present(value)) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (final DateTimeParseException _) {
            throw ApiException.badRequest(name + " must be an ISO-8601 instant, like 2026-12-01T09:00:00Z.");
        }
    }
}
