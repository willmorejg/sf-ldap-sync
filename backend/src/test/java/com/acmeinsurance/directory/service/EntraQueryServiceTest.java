package com.acmeinsurance.directory.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.EntraTokens;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.testsupport.FakeGraph;
import com.acmeinsurance.common.testsupport.TestEntraConfig;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.directory.db.Database;
import com.acmeinsurance.directory.db.SavedQueries;
import com.acmeinsurance.directory.model.Kinds;
import com.acmeinsurance.directory.testsupport.TestConfig;
import com.fasterxml.jackson.databind.ObjectMapper;

/** The query page on Entra: what it runs, and above all what it refuses to. */
class EntraQueryServiceTest {

    private static final String USER = "00000000-0000-0000-0000-000000000001";

    @TempDir
    Path tmp;

    private FakeGraph fake;
    private EntraEntryStore entries;
    private EntraTenant tenant;
    private EntraQueryService queries;
    private String tester;

    @BeforeEach
    void setUp() {
        fake = new FakeGraph();
        tester = fake.role("tester", "Policy tester");
        fake.role("directory.view-entries", "View entries");
        final TestConfig cfg = new TestConfig(tmp.resolve("t.db").toString(), false);
        final TestEntraConfig entra = new TestEntraConfig(fake);
        final GraphClient graph = new GraphClient(new GraphClient.Settings(fake.tokenUrl(), fake.graphUrl(),
                entra.graphScope(), FakeGraph.CLIENT_ID, FakeGraph.CLIENT_SECRET), new ObjectMapper());
        tenant = new EntraTenant(graph, entra);
        final Database db = new Database(cfg);
        entries = new EntraEntryStore(graph, new Kinds(cfg), new AuditLog(db), tenant,
                new EntraObjects(graph, entra, tenant), cfg);
        queries = new EntraQueryService(graph, tenant, new SavedQueries(db), new ObjectMapper(),
                new EntraTokens(entra, new ObjectMapper()), cfg);
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    private String create(final String kind, final String parent, final Map<String, Object> attributes) {
        return (String) entries.create(null, kind, parent == null ? Map.of("attributes", attributes)
                : Map.of("attributes", attributes, "parentId", parent)).get("id");
    }

    @SuppressWarnings("unchecked")
    private static List<String> titles(final Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("entries")).stream().map(e -> (String) e.get("dn")).toList();
    }

    @Test
    void answersWhichFeaturesAPersonHas() {
        final String id = create("agent", null, Map.of("uid", "a1", "sn", "One", "acmeFeatureDN",
                List.of("feature:tester")));
        final Map<String, Object> r = queries.run(Map.of("path", "/users/" + id + "/appRoleAssignments", "where",
                Map.of("property", "resourceId", "in", List.of(tenant.apiServicePrincipal()))));
        assertEquals(1, r.get("count"));
        assertTrue(titles(r).getFirst().endsWith("· tester"), titles(r).toString());
        final Map<String, Object> other = queries.run(Map.of("path", "/users/" + id + "/appRoleAssignments", "where",
                Map.of("property", "appRoleId", "in", List.of("another-role"))));
        assertEquals(0, other.get("count"));
    }

    @Test
    void expandsAccountGrantsDownwardsNeverUp() {
        final String agency = create("agency", null, Map.of("cn", "UA1"));
        final String first = create("agreement", agency, Map.of("cn", "A1"));
        create("book", first, Map.of("cn", "B1"));
        create("agreement", agency, Map.of("cn", "A2"));
        final String agent = create("agent", null, Map.of("uid", "a1", "sn", "One", "acmeAccountDN", List.of(first)));
        final Map<String, Object> r = queries.run(Map.of("path", "/users/" + agent
                + "/memberOf/microsoft.graph.group", "each", "/groups/{id}/transitiveMembers/microsoft.graph.group"));
        // The agreement and its book: not the agency above, nor the agency's other agreement.
        assertEquals(List.of("A1", "B1"), titles(r));
    }

    @Test
    void searchesWithAFilterAndStopsAtTheLimit() {
        for (int i = 0; i < 5; i++) {
            create("member", null, Map.of("uid", "m" + i, "sn", "M" + i));
        }
        final String members = "/users?$filter=" + GraphClient.encode(tenant.ext("acmeUserType") + " eq 'member'")
                + "&$select=id,displayName&$top=3";
        final Map<String, Object> r = queries.run(Map.of("path", members, "sizeLimit", 3));
        assertEquals(3, r.get("count"));
        assertEquals(true, r.get("truncated"));
        assertEquals(tenant.ext("acmeUserType") + " eq 'member'", r.get("filter"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/applications", "/auditLogs/signIns", "/users/" + USER, "/users/" + USER + "/authentication/methods",
        "/users/../applications", "/users/" + USER + "/appRoleAssignments/../../x", "https://example.com/users",
        "/servicePrincipals/" + USER + "/appRoleAssignedTo", "/users#x", "/groups/" + USER + "/members/$ref",
        "/users?$expand=memberOf", "/users?$search=x", "/users?$select=id/../x", "/users?$top=5000",
        "/users?$filter=a%0Ab", "/users?$filter=%zz", "/users?$top=1&$top=2"})
    void refusesAnythingElse(final String path) {
        final Map<String, Object> body = Map.of("path", path);
        assertEquals(400, assertThrows(ApiException.class, () -> queries.run(body)).status());
    }

    @Test
    void checksTheFollowUpRequestAndTheWhereClauseToo() {
        final Map<String, Object> each = Map.of("path", "/users", "each", "/users/{id}/messages");
        final Map<String, Object> where = Map.of("path", "/users", "where", Map.of("property", "mail", "in",
                List.of("x")));
        assertThrows(ApiException.class, () -> queries.run(each));
        assertThrows(ApiException.class, () -> queries.run(where));
        final Map<String, Object> nothing = Map.of();
        assertThrows(ApiException.class, () -> queries.run(nothing));
    }

    @Test
    void offersTheFeaturesAndTheNamesAttributesHaveInEntra() {
        final Map<String, Object> s = queries.schema();
        assertEquals(FakeGraph.API_APP_ID, s.get("apiAppId"));
        assertEquals(fake.issuer(), s.get("issuer"));
        assertTrue(s.get("features").toString().contains(tester));
        assertTrue(s.get("users").toString().contains(tenant.ext("acmePolicyNumber")));
        assertTrue(s.get("groups").toString().contains(tenant.ext("acmeAccountLevel")));
    }

    @Test
    void savesAQueryAsThePageDescribesIt() throws SQLException {
        final SavedQueries.SavedQuery q = queries.save(null, Map.of("name", " Testers ", "query",
                Map.of("kind", "holders")));
        assertEquals("Testers", q.name());
        assertEquals("entra", q.baseDn());
        assertEquals("{\"kind\":\"holders\"}", q.filter());
        final Map<String, Object> unnamed = Map.of("query", Map.of("kind", "holders"));
        final Map<String, Object> empty = Map.of("name", "x");
        assertThrows(ApiException.class, () -> queries.save(null, unnamed));
        assertThrows(ApiException.class, () -> queries.save(null, empty));
    }
}
