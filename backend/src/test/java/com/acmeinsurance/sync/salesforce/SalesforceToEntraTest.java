package com.acmeinsurance.sync.salesforce;

import static com.acmeinsurance.common.testsupport.EntraSyncFixture.EXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.testsupport.EntraSyncFixture;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.core.SalesforceIds;

/**
 * The Salesforce sync writing to Entra (DIRECTORY=entra), against a fake Graph: the scenarios of
 * {@link SalesforceSyncServiceTest}, and what only Entra does. Same starting data: agencies AG1 and AG2, agreement
 * AGR1 under AG1 and AGR2 under AG2, book BK1 under AGR1; ada works for AG1 and also holds BK1, bob works for AG2.
 */
class SalesforceToEntraTest {

    private static final String AG1 = id("001", 1);
    private static final String AG2 = id("001", 2);
    private static final String AGR1 = id("001", 11);
    private static final String AGR2 = id("001", 12);
    private static final String BK1 = id("001", 21);
    private static final String ADA = id("005", 1);
    private static final String BOB = id("005", 2);
    private static final String ADA_CONTACT = id("003", 1);
    private static final String BOB_CONTACT = id("003", 2);
    private static final String ADA_UID = "ada@example.com";
    private static final String BOB_UID = "bob@example.com";
    private static final String[] ALL = {"AG1", "AG2", "AGR1", "AGR2", "BK1"};

    private final Map<String, String> props = new HashMap<>();
    private EntraSyncFixture entra;
    private SalesforceSyncServiceTest.FakeSalesforce sf;
    private SyncTarget target;

    @BeforeEach
    void setUp() {
        entra = new EntraSyncFixture();
        sf = new SalesforceSyncServiceTest.FakeSalesforce();
        sf.account(AG1, "AG1", "Agency", null, "First Agency");
        sf.account(AG2, "AG2", "Agency", null, "Second Agency");
        sf.account(AGR1, "AGR1", "Agreement", AG1, null);
        sf.account(AGR2, "AGR2", "Agreement", AG2, null);
        sf.account(BK1, "BK1", "Book", AGR1, "Book one");
        sf.user(ADA, ADA_UID, "Ada", "Lovelace", ADA_CONTACT, AG1);
        sf.user(BOB, BOB_UID, "Bob", "Builder", BOB_CONTACT, AG2);
        sf.entitlement(ADA_CONTACT, BK1);
        props.put("sync.accounts.soql", "SELECT ... FROM Account");
        props.put("sync.accounts.record-types.Agency", "agency");
        props.put("sync.accounts.record-types.Agreement", "agreement");
        props.put("sync.accounts.record-types.Book", "book");
        props.put("sync.agents.soql", "SELECT ... FROM User");
        props.put("sync.agents.agency-field", "Contact.AccountId");
        props.put("sync.agents.entitlement-soql", "SELECT ContactId, AccountId FROM AccountContactRelation");
        props.put("sync.agents.attributes.givenName", "FirstName");
        props.put("sync.agents.attributes.sn", "LastName");
        props.put("sync.agents.attributes.mail", "Email");
        props.put("sync.safety.max-remove-percent", "50");
    }

    @AfterEach
    void tearDown() {
        entra.close();
    }

    @Test
    void buildsTheAccountGroupsAndAgents() {
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(5, count(report, "accounts.created"));
        assertEquals(2, count(report, "agent.created"));
        assertEquals(Set.of("AG1"), entra.memberOf(entra.group("AGR1"), ALL));
        assertEquals(Set.of("AGR1"), entra.memberOf(entra.group("BK1"), ALL));
        final var book = entra.graph.group(entra.group("BK1"));
        assertEquals("book", book.path(EXT + "acmeAccountLevel").asText());
        assertEquals("salesforce", book.path(EXT + "acmeSource").asText());
        assertEquals(BK1, book.path(EXT + "acmeSalesforceId").asText());
        assertEquals("Book one", book.path("displayName").asText());
        assertEquals("AGR1", entra.graph.group(entra.group("AGR1")).path("displayName").asText());

        assertEquals("Ada Lovelace", entra.value(ADA_UID, "displayName"));
        assertEquals("agent", entra.value(ADA_UID, EXT + "acmeUserType"));
        assertEquals(ADA, entra.value(ADA_UID, EXT + "acmeSalesforceId"));
        assertEquals("ada_example.com@acmetest.onmicrosoft.com", entra.value(ADA_UID, "userPrincipalName"));
        assertEquals(ADA_UID, entra.graph.user(entra.user(ADA_UID)).path("identities").path(0)
                .path("issuerAssignedId").asText());
        assertEquals(Set.of("AG1", "BK1"), grants(ADA_UID));
        assertEquals(Set.of("AG2"), grants(BOB_UID));
    }

    @Test
    void secondRunWritesNothing() {
        sync();
        final int writes = entra.graph.writes();
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(5, count(report, "accounts.unchanged"));
        assertEquals(2, count(report, "agent.unchanged"));
        assertEquals(writes, entra.graph.writes());
    }

    @Test
    void aRunRightAfterAnotherDoesNotMakeThingsTwiceWhileSearchesLag() {
        entra.graph.searchLags(true);
        sync();
        assertEquals(5, entra.graph.groupCount());
        entra.graph.hide(entra.group("AG1"), 3);
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(5, entra.graph.groupCount());
        assertEquals(2, entra.graph.userCount());
        assertEquals(5, count(report, "accounts.unchanged"));
        assertEquals(2, count(report, "agent.unchanged"));
    }

    @Test
    void runsThatFollowQuicklyDoNotMissWhatReadsOfPeopleDoNotShowYet() {
        entra.graph.freezeUserReads(true);
        sync();
        sf.remove(BOB);
        assertEquals(1, count(sync(), "agent.deactivated"));
        sf.user(BOB, BOB_UID, "Bob", "Builder", BOB_CONTACT, AG2);
        sf.remove(AGR1);
        sf.remove(BK1);
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(1, count(report, "agent.reactivated"));
        assertEquals(2, count(report, "accounts.deleted"));
        assertTrue(entra.graph.user(entra.user(BOB_UID)).path("accountEnabled").asBoolean());
        assertEquals(Set.of("AG1"), grants(ADA_UID));
    }

    @Test
    void waitsForNewObjectsToReachEveryReplica() {
        entra.graph.lag(3);
        assertNoErrors(sync());
        assertEquals(Set.of("AGR1"), entra.memberOf(entra.group("BK1"), ALL));
        assertEquals(Set.of("AG1", "BK1"), grants(ADA_UID));
    }

    @Test
    void movesABookToItsNewAgreementAndKeepsItsGrants() {
        sync();
        final String book = entra.group("BK1");
        sf.account(BK1, "BK1", "Book", AGR2, "Book one");
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(1, count(report, "accounts.moved"));
        assertEquals(book, entra.group("BK1"));
        assertEquals(Set.of("AGR2"), entra.memberOf(book, "AGR1", "AGR2"));
        assertEquals(Set.of("AG1", "BK1"), grants(ADA_UID));
    }

    @Test
    void renamesAnAgencyInPlace() {
        sync();
        final String agency = entra.group("AG1");
        sf.account(AG1, "AG1X", "Agency", null, "First Agency");
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(1, count(report, "accounts.renamed"));
        assertEquals(agency, entra.group("AG1X"));
        assertTrue(entra.graph.membersOf(agency).contains(entra.group("AGR1")));
    }

    @Test
    void twoAccountsCanSwapNumbersInOneRun() {
        sync();
        final String first = entra.group("AG1");
        sf.account(AG1, "AG2", "Agency", null, "First Agency");
        sf.account(AG2, "AG1", "Agency", null, "Second Agency");
        assertNoErrors(sync());
        assertEquals(first, entra.group("AG2"));
    }

    @Test
    void deletesAccountsGoneFromSalesforceWithTheirGrants() {
        sync();
        sf.remove(AGR1);
        sf.remove(BK1);
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(2, count(report, "accounts.deleted"));
        assertNull(entra.group("AGR1"));
        assertNull(entra.group("BK1"));
        assertEquals(Set.of("AG1"), grants(ADA_UID));
    }

    @Test
    void keepsAGoneAccountThatHasOthersBelowIt() {
        sync();
        final String byHand = entra.handMade("book", "BK-HAND");
        entra.graph.putMember(entra.group("AGR1"), byHand);
        sf.remove(AGR1);
        sf.remove(BK1);
        final Map<String, Object> report = sync();

        assertTrue(errors(report).stream().anyMatch(e -> e.contains("still has accounts below it")),
                errors(report).toString());
        assertNotNull(entra.group("AGR1"));
        assertNotNull(entra.group("BK-HAND"));
    }

    @Test
    void neverTouchesClientOrFeatureGrants() {
        sync();
        final String client = entra.handMade("client", "CL0001");
        entra.graph.putMember(client, entra.user(ADA_UID));
        entra.graph.putMember(entra.group("AG2"), entra.user(ADA_UID));
        target = null; // later: the sync no longer remembers what it just wrote
        assertNoErrors(sync());
        // The hand-added agency grant is pruned, the client grant stays.
        assertEquals(Set.of("AG1", "BK1", "CL0001"), entra.memberOf(entra.user(ADA_UID), "AG1", "AG2", "BK1",
                "CL0001"));
    }

    @Test
    void locksAgentsWhoDisappearInsteadOfDeletingThem() {
        sync();
        sf.remove(BOB);
        final Map<String, Object> locked = sync();

        assertNoErrors(locked);
        assertEquals(1, count(locked, "agent.deactivated"));
        assertFalse(entra.graph.user(entra.user(BOB_UID)).path("accountEnabled").asBoolean());
        assertNotNull(entra.value(BOB_UID, EXT + "acmeDeactivated"));

        sf.user(BOB, BOB_UID, "Bob", "Builder", BOB_CONTACT, AG2);
        final Map<String, Object> back = sync();
        assertNoErrors(back);
        assertEquals(1, count(back, "agent.reactivated"));
        assertTrue(entra.graph.user(entra.user(BOB_UID)).path("accountEnabled").asBoolean());
        assertNull(entra.value(BOB_UID, EXT + "acmeDeactivated"));
    }

    @Test
    void aNewUsernameRenamesTheSameUser() {
        sync();
        final String id = entra.user(ADA_UID);
        sf.user(ADA, "ada.king@example.com", "Ada", "King", ADA_CONTACT, AG1);
        final Map<String, Object> report = sync();

        assertNoErrors(report);
        assertEquals(1, count(report, "agent.renamed"));
        assertEquals(id, entra.user("ada.king@example.com"));
        assertEquals("ada.king_example.com@acmetest.onmicrosoft.com",
                entra.value("ada.king@example.com", "userPrincipalName"));
        assertEquals("ada.king@example.com", entra.graph.user(id).path("identities").path(0)
                .path("issuerAssignedId").asText());
    }

    @Test
    void anEmailAddressSomeoneElseHasFailsOnlyThatAgent() {
        sf.user(BOB, BOB_UID, "Bob", "Builder", BOB_CONTACT, AG2);
        sf.user(ADA, ADA_UID, "Ada", "Lovelace", ADA_CONTACT, AG1);
        entra.graph.putUser(Map.of("userPrincipalName", "x@acmetest.onmicrosoft.com", "identities",
                List.of(Map.of("signInType", "emailAddress", "issuerAssignedId", BOB_UID))));
        final Map<String, Object> report = sync();

        assertEquals(1, errors(report).size(), errors(report).toString());
        assertTrue(errors(report).getFirst().contains("already signs in with " + BOB_UID), errors(report).toString());
        assertNotNull(entra.user(ADA_UID));
        assertNull(entra.user(BOB_UID));
    }

    @Test
    void anEmptySourceRemovesNothing() {
        sync();
        sf.clear();
        final Map<String, Object> report = sync();

        assertTrue(errors(report).stream().anyMatch(e -> e.startsWith("accounts not removed")));
        assertTrue(errors(report).stream().anyMatch(e -> e.startsWith("agents not deactivated")));
        assertEquals(5, entra.graph.groupCount());
        assertNull(entra.value(ADA_UID, EXT + "acmeDeactivated"));
    }

    @Test
    void refusesToRemoveMoreThanTheLimitInOneRun() {
        props.put("sync.safety.max-remove-percent", "10");
        sync();
        sf.remove(BK1);
        assertTrue(errors(sync()).stream().anyMatch(e -> e.contains("above the 10% limit")));
        assertNotNull(entra.group("BK1"));
    }

    @Test
    void leavesAHandMadeAccountAloneUnlessToldToAdoptIt() {
        final String byHand = entra.handMade("agency", "AG1");
        final Map<String, Object> refused = sync();
        assertTrue(errors(refused).stream().anyMatch(e -> e.contains("created by hand")), errors(refused).toString());
        assertEquals("manual", entra.graph.group(byHand).path(EXT + "acmeSource").asText());
        assertNull(entra.group("AGR1"));
        assertNotNull(entra.group("AGR2"));

        props.put("sync.safety.adopt-unowned", "true");
        target = null;
        final Map<String, Object> adopted = sync();
        assertNoErrors(adopted);
        assertEquals(1, count(adopted, "accounts.adopted"));
        assertEquals(AG1, entra.graph.group(byHand).path(EXT + "acmeSalesforceId").asText());
        assertEquals(Set.of("AG1"), entra.memberOf(entra.group("AGR1"), ALL));
    }

    @Test
    void setsTheUnderwritingCompanyOfAgreementsByName() {
        final String company = entra.handMade("underwriting-company", "Big Insurance UW Co");
        props.put("sync.accounts.underwriting-company-field", "Underwriting_Company__r.Name");
        sf.underwriting(AGR1, "big insurance uw co");
        assertNoErrors(sync());
        assertEquals(company, underwriter("AGR1"));
        assertNull(underwriter("AGR2"));

        sf.underwriting(AGR1, "No Such Underwriter");
        final Map<String, Object> unknown = sync();
        assertTrue(errors(unknown).getFirst().contains("'No Such Underwriter' is not in the directory"));
        assertEquals(company, underwriter("AGR1"));

        sf.underwriting(AGR1, null);
        assertNoErrors(sync());
        assertNull(underwriter("AGR1"));
    }

    @Test
    void dryRunWritesNothing() {
        props.put("sync.safety.dry-run", "true");
        final Map<String, Object> report = sync();
        assertNoErrors(report);
        assertEquals(5, count(report, "accounts.created"));
        assertEquals(2, count(report, "agent.created"));
        assertEquals(0, entra.graph.writes());
    }

    // ---- helpers -----------------------------------------------------------

    /** One target for a test's runs, as in the app: it remembers the groups it made. */
    private Map<String, Object> sync() {
        final SyncConfig cfg = EntraSyncFixture.config(props);
        if (target == null) {
            target = entra.target(cfg);
        }
        return new SalesforceSyncService(cfg, sf, target).fullSync();
    }

    private Set<String> grants(final String uid) {
        return entra.memberOf(entra.user(uid), ALL);
    }

    private String underwriter(final String cn) {
        return entra.graph.group(entra.group(cn)).path(EXT + "acmeUnderwritingCompanyDN").asText(null);
    }

    private static String id(final String prefix, final int n) {
        return SalesforceIds.to18(prefix + String.format("%012d", n));
    }

    @SuppressWarnings("unchecked")
    private static int count(final Map<String, Object> report, final String key) {
        return ((Map<String, Integer>) report.get("counts")).getOrDefault(key, 0);
    }

    @SuppressWarnings("unchecked")
    private static List<String> errors(final Map<String, Object> report) {
        return (List<String>) report.get("errors");
    }

    private static void assertNoErrors(final Map<String, Object> report) {
        assertTrue(errors(report).isEmpty(), () -> "unexpected errors: " + errors(report));
    }
}
