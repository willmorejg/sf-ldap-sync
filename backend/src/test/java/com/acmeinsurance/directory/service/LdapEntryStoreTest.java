package com.acmeinsurance.directory.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.directory.db.Database;
import com.acmeinsurance.directory.ldap.Ldap;
import com.acmeinsurance.directory.model.Kinds;
import com.acmeinsurance.directory.testsupport.TestConfig;
import com.acmeinsurance.common.ldap.LdapConnections;
import com.acmeinsurance.common.testsupport.TestDirectory;
import com.acmeinsurance.common.testsupport.TestLdapConfig;
import com.unboundid.ldap.sdk.SearchResultEntry;

class LdapEntryStoreTest {

    private static final String BASE = TestDirectory.BASE;
    private static final String AGENCY = "cn=AG0042,ou=agencies,ou=accounts," + BASE;
    private static final String AGREEMENT = "cn=AGR-0042-01," + AGENCY;
    private static final String SECOND_COMPANY = "cn=Second Mutual Underwriters,ou=underwritingCompanies," + BASE;
    private static final String SF_AGENT = "uid=sf.agent,ou=agents,ou=people," + BASE;

    @TempDir
    Path tmp;

    private TestDirectory dir;
    private LdapConnections connections;
    private Ldap ldap;
    private AuditLog audit;
    private LdapEntryStore entries;
    private Session session;

    @BeforeEach
    void setUp() throws Exception {
        dir = new TestDirectory(TestDirectory.ALL_SAMPLES);
        start(false);
        session = new Session("s1", Instant.now());
        session.update("csr1", "CSR One", Set.of("view-entries", "edit-entries"), "at", Instant.now(), "rt");
        dir.add("dn: " + SF_AGENT, "objectClass: inetOrgPerson", "objectClass: acmeUser",
                "objectClass: acmeAccountAccess", "objectClass: acmeFeatureAccess", "objectClass: acmeSyncManaged",
                "uid: sf.agent", "cn: SF Agent", "sn: Agent", "acmeUserType: agent", "acmeSource: salesforce",
                "acmeAccountDN: " + AGENCY);
    }

    private void start(final boolean sfManagesCompany) {
        if (connections != null) {
            connections.close();
        }
        final TestConfig cfg = new TestConfig(tmp.resolve("t.db").toString(), sfManagesCompany);
        connections = new LdapConnections(new TestLdapConfig(dir.url()));
        ldap = new Ldap(connections, new TestLdapConfig(dir.url()));
        audit = new AuditLog(new Database(cfg));
        entries = new LdapEntryStore(ldap, new Kinds(cfg), audit, cfg);
    }

    @AfterEach
    void tearDown() {
        connections.close();
        dir.close();
    }

    private static Map<String, Object> attrs(final Object... kv) {
        final java.util.LinkedHashMap<String, Object> a = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            a.put((String) kv[i], kv[i + 1]);
        }
        return Map.of("attributes", a);
    }

    @Test
    void createsAMemberAsHandMadeWithTheUserTypeAndAFullName() throws Exception {
        final Map<String, Object> v = entries.create(session, "member", attrs("uid", List.of("jdoe"),
                "givenName", List.of("Jane"), "sn", List.of("Doe"), "acmePolicyNumber", List.of("P-1", "P-2")));
        final String dn = "uid=jdoe,ou=members,ou=people," + BASE;
        assertEquals(dn, v.get("dn"));
        final SearchResultEntry e = dir.get(dn);
        assertEquals("member", e.getAttributeValue("acmeUserType"));
        assertEquals("manual", e.getAttributeValue("acmeSource"));
        assertEquals("Jane Doe", e.getAttributeValue("cn"));
        assertEquals(2, e.getAttributeValues("acmePolicyNumber").length);
        assertTrue(e.hasObjectClass("acmeMemberAccess"));
        assertEquals("create", audit.recent(null, null, null, null, null, 10).getFirst().get("action"));
    }

    @Test
    void storesAMailingAddressWithTheZipCodeInTheDirectorysForm() throws Exception {
        entries.create(session, "member", attrs("uid", List.of("addr"), "sn", List.of("Addr"),
                "street", List.of("12 Elm Street"), "acmeAddressLine2", List.of("Apt 4B"), "l", List.of("Columbus"),
                "st", List.of("oh"), "postalCode", List.of("432151234")));
        final String dn = "uid=addr,ou=members,ou=people," + BASE;
        assertEquals("OH", dir.get(dn).getAttributeValue("st"));
        assertEquals("43215-1234", dir.get(dn).getAttributeValue("postalCode"));

        final String id = Ids.encode(dn);
        final Map<String, Object> badZip = attrs("postalCode", List.of("4321"));
        final ApiException e = assertThrows(ApiException.class, () -> entries.update(session, "member", id, badZip));
        assertEquals(400, e.status());
        assertEquals("43215-1234", dir.get(dn).getAttributeValue("postalCode"));
        // Only the given attributes change: line 2 stays when line 1 does.
        entries.update(session, "member", id, attrs("street", List.of("14 Elm Street")));
        assertEquals("Apt 4B", dir.get(dn).getAttributeValue("acmeAddressLine2"));
    }

    @Test
    void refusesAttributesTheKindDoesNotHaveAndMissingRequiredOnes() {
        final Map<String, Object> notOfTheKind =
                attrs("uid", List.of("x"), "sn", List.of("X"), "acmeAccountDN", List.of(AGENCY));
        final Map<String, Object> noLastName = attrs("uid", List.of("x"));
        final Map<String, Object> none = attrs();
        assertThrows(ApiException.class, () -> entries.create(session, "member", notOfTheKind));
        assertThrows(ApiException.class, () -> entries.create(session, "member", noLastName));
        assertThrows(ApiException.class, () -> entries.create(session, "no-such-kind", none));
    }

    @Test
    void createsAgreementsUnderTheirAgency() throws Exception {
        final Map<String, Object> body = new java.util.HashMap<>(attrs("cn", List.of("AGR-0042-09"),
                "acmeUnderwritingCompanyDN", List.of(SECOND_COMPANY)));
        body.put("parentId", Ids.encode(AGENCY));
        entries.create(session, "agreement", body);
        final SearchResultEntry e = dir.get("cn=AGR-0042-09," + AGENCY);
        assertEquals(SECOND_COMPANY, e.getAttributeValue("acmeUnderwritingCompanyDN"));
        final Map<String, Object> list = entries.list("agreement", null, Ids.encode(AGENCY));
        assertEquals(3, ((List<?>) list.get("items")).size());
    }

    @Test
    void anAgreementNeedsAnAgencyParent() {
        final Map<String, Object> noParent = attrs("cn", List.of("X"));
        assertThrows(ApiException.class, () -> entries.create(session, "agreement", noParent));
    }

    @Test
    void updateReplacesAndRemovesOnlyTheGivenAttributes() throws Exception {
        final String id = Ids.encode(AGREEMENT);
        entries.update(session, "agreement", id, attrs("displayName", List.of("Property"), "description", List.of()));
        SearchResultEntry e = dir.get(AGREEMENT);
        assertEquals("Property", e.getAttributeValue("displayName"));
        assertNotNull(e.getAttributeValue("acmeUnderwritingCompanyDN"));
        entries.update(session, "agreement", id, attrs("acmeUnderwritingCompanyDN", List.of()));
        e = dir.get(AGREEMENT);
        assertNull(e.getAttributeValue("acmeUnderwritingCompanyDN"));
        final Map<String, Object> rename = attrs("cn", List.of("AGR-RENAMED"));
        assertThrows(ApiException.class, () -> entries.update(session, "agreement", id, rename));
    }

    @Test
    void salesforceEntriesOnlyAllowTheAttributesTheSyncLeavesAlone() throws Exception {
        final String id = Ids.encode(SF_AGENT);
        final Map<String, Object> mail = attrs("mail", List.of("a@example.com"));
        final ApiException e = assertThrows(ApiException.class, () -> entries.update(session, "agent", id, mail));
        assertEquals(409, e.status());
        entries.update(session, "agent", id,
                attrs("acmeFeatureDN", List.of("cn=view-entries,cn=directory,ou=features," + BASE)));
        assertEquals(1, dir.get(SF_AGENT).getAttributeValues("acmeFeatureDN").length);
        assertEquals(409, assertThrows(ApiException.class, () -> entries.delete(session, "agent", id)).status());
        final Map<String, Object> view = entries.get("agent", id);
        assertEquals("salesforce", view.get("managedBy"));
        assertEquals(List.of("acmeFeatureDN"), view.get("editable"));
        assertEquals(false, view.get("deletable"));
    }

    @Test
    void theUnderwritingCompanyOfASalesforceAgreementIsReadOnlyWhenTheSyncManagesIt() throws Exception {
        dir.modify("dn: " + AGREEMENT, "changetype: modify", "add: objectClass", "objectClass: acmeSyncManaged", "-",
                "add: acmeSource", "acmeSource: salesforce");
        final String id = Ids.encode(AGREEMENT);
        final Map<String, Object> change = attrs("acmeUnderwritingCompanyDN", List.of(SECOND_COMPANY));
        entries.update(session, "agreement", id, change);
        assertEquals(SECOND_COMPANY, dir.get(AGREEMENT).getAttributeValue("acmeUnderwritingCompanyDN"));
        start(true);
        final Map<String, Object> clear = attrs("acmeUnderwritingCompanyDN", List.of());
        assertThrows(ApiException.class, () -> entries.update(session, "agreement", id, clear));
    }

    @Test
    void deletesHandMadeLeavesButNotParents() throws Exception {
        final String agency = Ids.encode(AGENCY);
        assertThrows(Exception.class, () -> entries.delete(session, "agency", agency));
        final String book = "cn=BK-000340,cn=AGR-0042-02," + AGENCY;
        entries.delete(session, "book", Ids.encode(book));
        assertNull(dir.get(book));
    }

    @Test
    void anEntryIsOnlyFoundAsItsOwnKind() {
        final String agreement = Ids.encode(AGREEMENT);
        assertEquals(404, assertThrows(ApiException.class, () -> entries.get("agency", agreement)).status());
        assertThrows(ApiException.class, () -> entries.get("agreement", "not-base64!"));
    }

    @Test
    void locksUnlocksAndResetsPasswords() throws Exception {
        final String id = Ids.encode(SF_AGENT);
        entries.lock(session, "agent", id);
        assertEquals("000001010000Z", dir.get(SF_AGENT).getAttributeValue("pwdAccountLockedTime"));
        entries.unlock(session, "agent", id);
        assertFalse(dir.get(SF_AGENT).hasAttribute("pwdAccountLockedTime"));

        final Map<String, Object> reset = entries.resetPassword(session, "agent", id);
        final String temp = (String) reset.get("temporaryPassword");
        assertTrue(temp.matches("[A-Za-z0-9]{4}(-[A-Za-z0-9]{4}){3}"), temp);
        final SearchResultEntry e = dir.get(SF_AGENT);
        assertEquals("TRUE", e.getAttributeValue("pwdReset"));
        assertEquals(temp, e.getAttributeValue("userPassword"));
        assertFalse(audit.recent(null, null, null, null, null, 10).toString().contains(temp));

        final String agency = Ids.encode(AGENCY);
        assertThrows(ApiException.class, () -> entries.lock(session, "agency", agency));
    }

    @Test
    void aDeactivatedPersonCannotBeUnlockedHere() throws Exception {
        dir.modify("dn: " + SF_AGENT, "changetype: modify", "add: acmeDeactivated", "acmeDeactivated: 20261101000000Z",
                "-", "add: pwdAccountLockedTime", "pwdAccountLockedTime: 000001010000Z");
        final String id = Ids.encode(SF_AGENT);
        assertEquals(409, assertThrows(ApiException.class, () -> entries.unlock(session, "agent", id)).status());
    }

    @Test
    void listsSearchesAndLooksUp() throws Exception {
        final Map<String, Object> agents = entries.list("agent", "sf", null);
        assertEquals(1, ((List<?>) agents.get("items")).size());
        final List<Map<String, Object>> found = entries.lookup("agency,agreement", "0042");
        assertEquals(3, found.size());
        assertEquals("AG0042", found.getFirst().get("label"));
        assertEquals("AG0042 / AGR-0042-01", found.get(1).get("label"));
        assertEquals(11, new Kinds(new TestConfig(tmp.resolve("k.db").toString(), false)).all().size());
    }
}
