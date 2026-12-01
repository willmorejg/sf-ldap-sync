package com.acmeinsurance.directory.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.testsupport.TestConfig;

class AuditLogTest {

    @TempDir
    Path tmp;

    private AuditLog audit;

    @BeforeEach
    void setUp() {
        audit = new AuditLog(new Database(new TestConfig(tmp.resolve("audit.db").toString(), false)));
        audit.record(Instant.parse("2026-12-01T09:00:00Z"), "csr.one", "create", "client",
                "cn=C1,ou=clients,ou=accounts,dc=acmeinsurance,dc=com", "attributes: cn");
        // A fraction of a second: Instant.toString() then sorts after "...:00Z" as text.
        audit.record(Instant.parse("2026-12-01T10:00:00.500Z"), "CSR.Two", "update", "client",
                "cn=C1,ou=clients,ou=accounts,dc=acmeinsurance,dc=com", "changed: description");
        audit.record(Instant.parse("2026-12-01T10:00:00Z"), "csr.one", "lock", "agent",
                "uid=pdoe,ou=agents,ou=people,dc=acmeinsurance,dc=com", null);
        audit.record(Instant.parse("2026-12-02T08:30:00Z"), "gone.user", "delete", "client",
                "cn=C1,ou=clients,ou=accounts,dc=acmeinsurance,dc=com", null);
    }

    private List<Object> ids(final List<Map<String, Object>> rows) {
        return rows.stream().map(r -> r.get("id")).toList();
    }

    private List<Map<String, Object>> find(final String q, final String actor, final String action, final String from,
                                           final String to) throws SQLException {
        return audit.recent(q, actor, action, from, to, null);
    }

    @Test
    void newestFirstWithoutFilters() throws SQLException {
        assertEquals(List.of(4L, 3L, 2L, 1L), ids(find(null, null, null, null, null)));
        assertEquals(List.of(4L, 3L), ids(audit.recent(" ", "", null, "", null, 2)));
    }

    @Test
    void actorIsTheWholeUserNameInAnyCase() throws SQLException {
        assertEquals(List.of(2L), ids(find(null, "csr.two", null, null, null)));
        assertEquals(List.of(3L, 1L), ids(find(null, " CSR.ONE ", null, null, null)));
        assertEquals(List.of(), ids(find(null, "csr", null, null, null)));
        // Deleted users are still found by name: the log keeps it.
        assertEquals(List.of(4L), ids(find(null, "gone.user", null, null, null)));
    }

    @Test
    void actionIsExact() throws SQLException {
        assertEquals(List.of(3L), ids(find(null, null, "lock", null, null)));
        assertEquals(List.of(), ids(find(null, null, "loc", null, null)));
    }

    @Test
    void timeRangeIncludesFromAndExcludesTo() throws SQLException {
        assertEquals(List.of(3L, 2L), ids(find(null, null, null, "2026-12-01T10:00:00Z", "2026-12-01T10:00:01Z")));
        assertEquals(List.of(1L), ids(find(null, null, null, null, "2026-12-01T10:00:00Z")));
        assertEquals(List.of(4L), ids(find(null, null, null, "2026-12-01T10:00:01Z", null)));
        // Offsets are accepted, and a fraction of a second in a bound is ignored.
        assertEquals(List.of(3L, 2L),
                ids(find(null, null, null, "2026-12-01T05:00:00.999-05:00", "2026-12-01T11:00:00Z")));
    }

    @Test
    void filtersCombine() throws SQLException {
        assertEquals(List.of(1L), ids(find("C1", "csr.one", null, null, "2026-12-01T12:00:00Z")));
        assertEquals(List.of(), ids(find(null, "csr.one", "update", null, null)));
    }

    @Test
    void refusesBadTimes() {
        assertEquals(400, assertThrows(ApiException.class,
                () -> find(null, null, null, "yesterday", null)).status());
        assertEquals(400, assertThrows(ApiException.class,
                () -> find(null, null, null, "2026-12-02T00:00:00Z", "2026-12-01T00:00:00Z")).status());
        assertEquals(400, assertThrows(ApiException.class,
                () -> find(null, null, null, "2026-12-01T00:00:00Z", "2026-12-01T00:00:00Z")).status());
    }
}
