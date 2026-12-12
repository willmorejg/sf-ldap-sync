package com.acmeinsurance.directory.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.testsupport.FakeGraph;
import com.acmeinsurance.common.testsupport.TestEntraConfig;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.directory.db.Database;
import com.acmeinsurance.directory.model.Kinds;
import com.acmeinsurance.directory.testsupport.TestConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** InsureDirectory on Microsoft Entra ID, against a fake Microsoft Graph. */
class EntraEntryStoreTest {

    private static final String EXT = "extension_" + FakeGraph.API_APP_ID.replace("-", "") + "_";

    @TempDir
    Path tmp;

    private FakeGraph fake;
    private AuditLog audit;
    private EntraEntryStore entries;
    private Session session;
    private String viewRole;
    private String editRole;
    private String testerRole;

    @BeforeEach
    void setUp() {
        fake = new FakeGraph();
        viewRole = fake.role("directory.view-entries", "View entries");
        editRole = fake.role("directory.edit-entries", "Edit entries");
        testerRole = fake.role("tester", "Policy tester");
        final TestConfig cfg = new TestConfig(tmp.resolve("t.db").toString(), false);
        final TestEntraConfig entra = new TestEntraConfig(fake);
        final GraphClient graph = new GraphClient(new GraphClient.Settings(fake.tokenUrl(), fake.graphUrl(),
                entra.graphScope(), FakeGraph.CLIENT_ID, FakeGraph.CLIENT_SECRET), new ObjectMapper());
        audit = new AuditLog(new Database(cfg));
        final EntraTenant tenant = new EntraTenant(graph, entra);
        entries = new EntraEntryStore(graph, new Kinds(cfg), audit, tenant, new EntraObjects(graph, entra, tenant),
                cfg);
        session = new Session("s1", Instant.now());
        session.update("csr1", "CSR One", Set.of("view-entries", "edit-entries"), "at", Instant.now(), "rt");
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    private static Map<String, Object> attrs(final Object... kv) {
        final Map<String, Object> a = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            a.put((String) kv[i], kv[i + 1]);
        }
        return Map.of("attributes", a);
    }

    private static Map<String, Object> under(final String parentId, final Map<String, Object> body) {
        final Map<String, Object> b = new HashMap<>(body);
        b.put("parentId", parentId);
        return b;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> attributes(final Map<String, Object> view) {
        return (Map<String, List<String>>) view.get("attributes");
    }

    @Test
    void aMemberBecomesAUserWithExtensionsAndAnEmailSignIn() throws SQLException {
        final Map<String, Object> v = entries.create(session, "member", attrs("uid", List.of("jlee"),
                "givenName", List.of("Jordan"), "sn", List.of("Lee"), "mail", List.of("jordan@example.com"),
                "telephoneNumber", List.of("+1 937 555 0144"), "st", List.of("oh"), "postalCode", List.of("454021234"),
                "acmePolicyNumber", List.of("HO-1", "PA-2")));
        final JsonNode u = fake.user((String) v.get("id"));
        assertEquals("jlee@" + FakeGraph.DOMAIN, u.path("userPrincipalName").asText());
        assertEquals("Jordan Lee", u.path("displayName").asText());
        assertEquals("Lee", u.path("surname").asText());
        assertEquals("OH", u.path("state").asText());
        assertEquals("45402-1234", u.path("postalCode").asText());
        assertEquals("+1 937 555 0144", u.path("businessPhones").path(0).asText());
        assertEquals("member", u.path(EXT + "acmeUserType").asText());
        assertEquals("manual", u.path(EXT + "acmeSource").asText());
        assertEquals("jlee", u.path(EXT + "uid").asText());
        assertEquals(2, u.path(EXT + "acmePolicyNumber").size());
        assertEquals("emailAddress", u.path("identities").path(0).path("signInType").asText());
        assertTrue(u.path("passwordProfile").path("forceChangePasswordNextSignIn").asBoolean());

        // Read back in LDAP terms, as the forms expect.
        final Map<String, List<String>> a = attributes(entries.get("member", (String) v.get("id")));
        assertEquals(List.of("jlee"), a.get("uid"));
        assertEquals(List.of("Jordan Lee"), a.get("cn"));
        assertEquals(List.of("HO-1", "PA-2"), a.get("acmePolicyNumber"));
        assertEquals(List.of("+1 937 555 0144"), a.get("telephoneNumber"));
        assertNull(v.get("managedBy"));
        assertEquals("create", audit.recent(null, null, null, null, null, 10).getFirst().get("action"));

        final Map<String, Object> again = attrs("uid", List.of("jlee"), "sn", List.of("Lee"));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.create(session, "member", again)).status());
        // A member is not found as an agent.
        final String id = (String) v.get("id");
        assertEquals(404, assertThrows(ApiException.class, () -> entries.get("agent", id)).status());
    }

    @Test
    void anUpdateChangesOnlyTheGivenFieldsAndClearsEmptiedOnes() {
        final String id = (String) entries.create(session, "member", attrs("uid", List.of("m1"), "sn",
                List.of("One"), "mail", List.of("m1@example.com"), "acmeAddressLine2", List.of("Apt 4B"),
                "acmePolicyNumber", List.of("P-1"))).get("id");
        entries.update(session, "member", id, attrs("acmeAddressLine2", List.of(), "acmePolicyNumber",
                List.of("P-1", "P-9")));
        final JsonNode u = fake.user(id);
        assertFalse(u.has(EXT + "acmeAddressLine2"));
        assertEquals(2, u.path(EXT + "acmePolicyNumber").size());
        assertEquals("m1@example.com", u.path("mail").asText());
        final Map<String, Object> rename = attrs("uid", List.of("m2"));
        assertEquals(400, assertThrows(ApiException.class, () -> entries.update(session, "member", id, rename))
                .status());
    }

    @Test
    void accountsAreNestedGroupsAndAgentGrantsAreMemberships() {
        final String agency = (String) entries.create(session, "agency", attrs("cn", List.of("UA1"),
                "displayName", List.of("Smoky Agency"))).get("id");
        final String agreement = (String) entries.create(session, "agreement",
                under(agency, attrs("cn", List.of("3456"), "displayName", List.of("Smoky Agreement")))).get("id");
        final String book = (String) entries.create(session, "book",
                under(agreement, attrs("cn", List.of("1234")))).get("id");
        assertEquals("agency", fake.group(agency).path(EXT + "acmeAccountLevel").asText());
        assertEquals(Set.of(agreement), fake.membersOf(agency));
        assertEquals(Set.of(book), fake.membersOf(agreement));

        final Map<String, Object> listed = entries.list("agreement", null, agency);
        assertEquals("UA1", listed.get("parentLabel"));
        assertEquals(1, ((List<?>) listed.get("items")).size());
        final Map<String, Object> bookView = entries.get("book", book);
        assertEquals("UA1 / 3456 / 1234", bookView.get("label"));
        assertEquals(agreement, bookView.get("parentId"));
        final List<Map<String, Object>> found = entries.lookup("agency,agreement,book", "smoky");
        assertEquals(List.of("UA1", "UA1 / 3456"), found.stream().map(m -> m.get("label")).toList());

        final String agent = (String) entries.create(session, "agent", attrs("uid", List.of("ppatel"),
                "sn", List.of("Patel"), "acmeAccountDN", List.of(agency), "acmeFeatureDN",
                List.of("feature:directory", "feature:tester"))).get("id");
        assertTrue(fake.membersOf(agency).contains(agent));
        assertEquals(Set.of(viewRole, editRole, testerRole), fake.rolesOf(agent));
        final Map<String, Object> v = entries.get("agent", agent);
        assertEquals(List.of(agency), attributes(v).get("acmeAccountDN"));
        assertEquals(List.of("feature:directory", "feature:tester"), attributes(v).get("acmeFeatureDN"));
        assertEquals("UA1 / 3456 / 1234", entries.get("book", book).get("label"));

        // Swap the agency for the book, and keep only one permission.
        entries.update(session, "agent", agent, attrs("acmeAccountDN", List.of(book), "acmeFeatureDN",
                List.of(viewRole)));
        assertFalse(fake.membersOf(agency).contains(agent));
        assertTrue(fake.membersOf(book).contains(agent));
        assertEquals(Set.of(viewRole), fake.rolesOf(agent));
        final Map<String, Object> after = entries.get("agent", agent);
        assertEquals("UA1 / 3456 / 1234", ((Map<?, ?>) after.get("labels")).get(book));
        assertEquals("directory / view-entries", ((Map<?, ?>) after.get("labels")).get(viewRole));

        final Map<String, Object> notAnAccount = attrs("acmeAccountDN", List.of(agent));
        assertEquals(400, assertThrows(ApiException.class,
                () -> entries.update(session, "agent", agent, notAnAccount)).status());
    }

    @Test
    void groupsWithEntriesBelowCannotBeDeletedAndLeavesCan() {
        final String agency = (String) entries.create(session, "agency", attrs("cn", List.of("UA2"))).get("id");
        final String agreement = (String) entries.create(session, "agreement",
                under(agency, attrs("cn", List.of("1010")))).get("id");
        assertEquals(409, assertThrows(ApiException.class, () -> entries.delete(session, "agency", agency)).status());
        entries.delete(session, "agreement", agreement);
        entries.delete(session, "agency", agency);
        assertNull(fake.group(agency));
        // Account numbers are unique per parent, as DNs are in LDAP.
        final String other = (String) entries.create(session, "agency", attrs("cn", List.of("UA3"))).get("id");
        final String again = (String) entries.create(session, "agreement", under(other, attrs("cn",
                List.of("1010")))).get("id");
        assertEquals("UA3 / 1010", entries.get("agreement", again).get("label"));
        final Map<String, Object> duplicate = under(other, attrs("cn", List.of("1010")));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.create(session, "agreement", duplicate))
                .status());
        final Map<String, Object> orphan = attrs("cn", List.of("9"));
        assertEquals(400, assertThrows(ApiException.class, () -> entries.create(session, "book", orphan)).status());
    }

    @Test
    void salesforceOwnedPeopleKeepTheirFieldsButTakeFeatureGrants() {
        final String agent = fake.putUser(Map.of("userPrincipalName", "sf.agent@" + FakeGraph.DOMAIN,
                "displayName", "SF Agent", "surname", "Agent", EXT + "uid", "sf.agent", EXT + "acmeUserType", "agent",
                EXT + "acmeSource", "salesforce"));
        final Map<String, Object> v = entries.get("agent", agent);
        assertEquals("salesforce", v.get("managedBy"));
        assertEquals(List.of("acmeFeatureDN"), v.get("editable"));
        final Map<String, Object> rename = attrs("cn", List.of("Other"));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.update(session, "agent", agent, rename))
                .status());
        entries.update(session, "agent", agent, attrs("acmeFeatureDN", List.of(testerRole)));
        assertEquals(Set.of(testerRole), fake.rolesOf(agent));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.delete(session, "agent", agent)).status());
    }

    @Test
    void locksUnlocksAndResetsPasswords() throws SQLException {
        final String id = (String) entries.create(session, "internal", attrs("uid", List.of("csr2"),
                "sn", List.of("Two"))).get("id");
        entries.lock(session, "internal", id);
        assertFalse(fake.user(id).path("accountEnabled").asBoolean());
        assertEquals(true, ((Map<?, ?>) entries.get("internal", id).get("status")).get("locked"));
        entries.unlock(session, "internal", id);
        assertTrue(fake.user(id).path("accountEnabled").asBoolean());

        // People sign in with an emailed code: there is no password to reset.
        assertEquals(400, assertThrows(ApiException.class, () -> entries.resetPassword(session, "internal", id))
                .status());
        assertEquals(3, audit.recent(null, null, null, null, null, 10).size());

        final String gone = fake.putUser(Map.of("displayName", "Gone", EXT + "uid", "gone", EXT + "acmeUserType",
                "agent", EXT + "acmeSource", "salesforce", EXT + "acmeDeactivated", "20261101000000Z"));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.unlock(session, "agent", gone)).status());
    }

    @Test
    void featuresAndPermissionsAreTheApiAppRolesAndReadOnly() {
        final Map<String, Object> features = entries.list("feature", null, null);
        assertEquals(List.of("directory", "tester"), ((List<?>) features.get("items")).stream()
                .map(i -> ((Map<?, ?>) i).get("rdn")).toList());
        final Map<String, Object> perms = entries.list("permission", null, "feature:directory");
        assertEquals(2, ((List<?>) perms.get("items")).size());
        assertEquals("directory", entries.get("permission", viewRole).get("parentLabel"));
        final Map<String, Object> body = attrs("cn", List.of("claims"));
        assertEquals(400, assertThrows(ApiException.class, () -> entries.create(session, "feature", body)).status());
    }

    @Test
    void theGraphClientReusesItsTokenRetriesThrottlingAndFollowsPages() {
        for (int i = 0; i < 120; i++) {
            fake.putUser(Map.of("displayName", "M" + i, EXT + "uid", "m" + i, EXT + "acmeUserType", "member"));
        }
        fake.throttle(1);
        final Map<String, Object> listed = entries.list("member", null, null);
        // 120 members over two pages of 100; the list stops at the configured limit (20) and says so.
        assertEquals(20, ((List<?>) listed.get("items")).size());
        assertEquals(true, listed.get("truncated"));
        assertEquals(1, ((List<?>) entries.list("member", "m119", null).get("items")).size());
        assertEquals(1, fake.tokens());
    }

    @Test
    void writesAreReadBackOnceEntraShowsThem() {
        // More than the Graph client's own three tries: the store keeps waiting.
        fake.lag(4);
        final Map<String, Object> agency = entries.create(session, "agency", attrs("cn", List.of("UA9")));
        assertEquals("UA9", agency.get("label"));
        // The agreement names an agency only seconds old.
        final Map<String, Object> agreement = entries.create(session, "agreement",
                under((String) agency.get("id"), attrs("cn", List.of("9001"))));
        assertEquals("UA9 / 9001", agreement.get("label"));
        final String id = (String) entries.create(session, "member", attrs("uid", List.of("lag1"),
                "sn", List.of("Lag"))).get("id");
        assertEquals(true, ((Map<?, ?>) entries.lock(session, "member", id).get("status")).get("locked"));
        final Map<String, Object> changed = entries.update(session, "member", id, attrs("mail",
                List.of("lag1@example.com")));
        assertEquals(List.of("lag1@example.com"), attributes(changed).get("mail"));
    }

    @Test
    void whatTheLookupReturnsCanBeSavedAsAReference() {
        final String company = (String) entries.create(session, "underwriting-company",
                attrs("cn", List.of("Acme Mutual"))).get("id");
        final String agency = (String) entries.create(session, "agency", attrs("cn", List.of("UA7"))).get("id");
        final String agreement = (String) entries.create(session, "agreement",
                under(agency, attrs("cn", List.of("0101")))).get("id");
        // The pickers store the dn of what they found.
        final Map<String, Object> picked = entries.lookup("underwriting-company", "acme").getFirst();
        assertEquals(company, picked.get("dn"));
        final Map<String, Object> saved = entries.update(session, "agreement", agreement,
                attrs("acmeUnderwritingCompanyDN", List.of(picked.get("dn"))));
        assertEquals(List.of(company), attributes(saved).get("acmeUnderwritingCompanyDN"));
        assertEquals("Acme Mutual", ((Map<?, ?>) saved.get("labels")).get(company));
        final String feature = (String) entries.lookup("feature", "test").getFirst().get("dn");
        assertEquals("feature:tester", feature);
    }

    @Test
    void theEmailIsTheSignInAddressAndEachPersonNeedsTheirOwn() {
        final String one = (String) entries.create(session, "internal", attrs("uid", List.of("one"), "sn",
                List.of("One"), "mail", List.of("me@example.com"))).get("id");
        // A tagged address is another address to Entra, though the mail reaches the same inbox.
        final String two = (String) entries.create(session, "member", attrs("uid", List.of("two"), "sn",
                List.of("Two"), "mail", List.of("me+member@example.com"))).get("id");
        final Map<String, Object> same = attrs("uid", List.of("three"), "sn", List.of("Three"), "mail",
                List.of("ME@example.com"));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.create(session, "member", same)).status());
        final Map<String, Object> taken = attrs("mail", List.of("me@example.com"));
        assertEquals(409, assertThrows(ApiException.class, () -> entries.update(session, "member", two, taken))
                .status());

        entries.update(session, "internal", one, attrs("mail", List.of("me+staff@example.com")));
        assertEquals("me+staff@example.com", fake.user(one).path("identities").path(0).path("issuerAssignedId")
                .asText());
        final Map<String, Object> none = attrs("mail", List.of());
        assertEquals(400, assertThrows(ApiException.class, () -> entries.update(session, "internal", one, none))
                .status());
    }
}
