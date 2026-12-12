package com.acmeinsurance.sync.csv;

import static com.acmeinsurance.common.testsupport.EntraSyncFixture.EXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.testsupport.EntraSyncFixture;

/** The CSV drop folder writing to Entra (DIRECTORY=entra), against a fake Graph. */
class CsvToEntraTest {

    private EntraSyncFixture entra;
    private CsvIntakeService csv;
    private String viewClaims;
    private String adjustClaims;
    private String readQuotes;

    @BeforeEach
    void setUp() {
        entra = new EntraSyncFixture();
        viewClaims = entra.graph.role("claims.view-claims", "View claims");
        adjustClaims = entra.graph.role("claims.adjust-claims", "Adjust claims");
        readQuotes = entra.graph.role("quoting.read-quotes", "Read quotes");
        entra.graph.role("quoting.write-quotes", "Write quotes");
        entra.handMade("client", "100234");
        csv = new CsvIntakeService(entra.target(EntraSyncFixture.config(Map.of())));
    }

    @AfterEach
    void tearDown() {
        entra.close();
    }

    private Map<String, Object> load(final String file, final String... lines) throws Exception {
        final String text = String.join("\n", lines) + "\n";
        return csv.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), file);
    }

    private String refused(final String file, final String... lines) {
        return assertThrows(IllegalStateException.class, () -> load(file, lines)).getMessage();
    }

    @Test
    void aMemberBecomesAUserWhoSignsInByEmail() throws Exception {
        load("members/m.csv", "uid,givenName,sn,mail,telephoneNumber,addressLine1,city,state,zip,policyNumbers",
                "m1,Mary,Miller,mary@example.com,+1 330 555 0111,215 Main Street,Wooster,oh,446911234,PA-1|HO-2");
        assertEquals("Mary Miller", entra.value("m1", "displayName"));
        assertEquals("member", entra.value("m1", EXT + "acmeUserType"));
        assertEquals("csv", entra.value("m1", EXT + "acmeSource"));
        assertEquals("OH", entra.value("m1", "state"));
        assertEquals("44691-1234", entra.value("m1", "postalCode"));
        assertEquals("mary@example.com", entra.graph.user(entra.user("m1")).path("identities").path(0)
                .path("issuerAssignedId").asText());
        assertEquals(2, entra.graph.user(entra.user("m1")).path(EXT + "acmePolicyNumber").size());
    }

    @Test
    void droppingTheSameFileAgainWritesNothing() throws Exception {
        final String[] file = {"uid,sn,mail,features,accounts", "carol,Csr,carol@example.com,claims,client:100234"};
        load("internal/staff.csv", file);
        final int writes = entra.graph.writes();
        load("internal/staff.csv", file);
        assertEquals(writes, entra.graph.writes());
        assertEquals(1, entra.graph.userCount());
    }

    @Test
    void aFileDroppedTwiceQuicklyFindsTheUserSearchesDoNotShowYet() throws Exception {
        entra.graph.searchLags(true);
        load("members/m.csv", "uid,sn,mail", "m1,One,one@example.com");
        load("members/m.csv", "uid,sn,mail", "m1,Uno,one@example.com");
        assertEquals(1, entra.graph.userCount());
        assertEquals("Uno", entra.value("m1", "surname"));
    }

    @Test
    void aFileDroppedAgainBeforeReadsCatchUpStillTakesGrantsAway() throws Exception {
        entra.graph.freezeUserReads(true);
        load("internal/staff.csv", "uid,sn,features,accounts", "carol,Csr,claims|quoting/read-quotes,client:100234");
        final String carol = entra.user("carol");
        load("internal/staff.csv", "uid,sn,features,accounts", "carol,Csr,claims/view-claims,");
        assertEquals(Set.of(viewClaims), entra.graph.rolesOf(carol));
        assertEquals(Set.of(), entra.memberOf(carol, "100234"));
        load("internal/staff.csv", "uid,sn,active", "carol,Csr,no");
        assertFalse(entra.graph.user(carol).path("accountEnabled").asBoolean());
    }

    @Test
    void aGrantTooNewToBeTakenAwayIsTriedAgain() throws Exception {
        load("internal/staff.csv", "uid,sn,features,accounts", "carol,Csr,claims,client:100234");
        entra.graph.refuseRevokes(3);
        load("internal/staff.csv", "uid,sn,features,accounts", "carol,Csr,claims/view-claims,");
        assertEquals(Set.of(viewClaims), entra.graph.rolesOf(entra.user("carol")));
        assertEquals(Set.of(), entra.memberOf(entra.user("carol"), "100234"));
    }

    @Test
    void aGrantThatStaysIsReportedNeverTakenForGone() throws Exception {
        load("internal/staff.csv", "uid,sn,accounts", "carol,Csr,client:100234");
        entra.graph.refuseRevokes(100);
        assertTrue(refused("internal/staff.csv", "uid,sn,accounts", "carol,Csr,").contains("has not taken this grant"));
        entra.graph.refuseRevokes(0);
        load("internal/staff.csv", "uid,sn,accounts", "carol,Csr,");
        assertEquals(Set.of(), entra.memberOf(entra.user("carol"), "100234"));
    }

    @Test
    void anotherInstanceTreatsGrantsThatAreThereAlreadyAsDone() throws Exception {
        final String[] file = {"uid,sn,features,accounts", "carol,Csr,claims,client:100234"};
        load("internal/staff.csv", "uid,sn", "carol,Csr");
        entra.graph.freezeUserReads(true);
        load("internal/staff.csv", file);
        csv = new CsvIntakeService(entra.target(EntraSyncFixture.config(Map.of())));
        load("internal/staff.csv", file);
        final String carol = entra.user("carol");
        assertEquals(Set.of(viewClaims, adjustClaims), entra.graph.rolesOf(carol));
        assertEquals(Set.of("100234"), entra.memberOf(carol, "100234"));
    }

    @Test
    void theFileOwnsItsPeoplesGrants() throws Exception {
        load("internal/staff.csv", "uid,sn,mail,features,accounts",
                "carol,Csr,carol@example.com,claims|quoting/read-quotes,client:100234");
        final String carol = entra.user("carol");
        assertEquals(Set.of(viewClaims, adjustClaims, readQuotes), entra.graph.rolesOf(carol));
        assertEquals(Set.of("100234"), entra.memberOf(carol, "100234"));

        // An absent column leaves grants alone; an empty cell removes them.
        load("internal/staff.csv", "uid,sn,features", "carol,Csr,claims/view-claims");
        assertEquals(Set.of(viewClaims), entra.graph.rolesOf(carol));
        assertEquals(Set.of("100234"), entra.memberOf(carol, "100234"));
        load("internal/staff.csv", "uid,sn,accounts", "carol,Csr,");
        assertEquals(Set.of(), entra.memberOf(carol, "100234"));
        assertEquals(Set.of(viewClaims), entra.graph.rolesOf(carol));
    }

    @Test
    void aBadReferenceFailsTheRowAndMakesNobody() throws Exception {
        assertTrue(refused("internal/s.csv", "uid,sn,features", "a1,Bad,nope").contains("no such feature"));
        assertTrue(refused("internal/s.csv", "uid,sn,accounts", "a2,Bad,client:999").contains("not in the directory"));
        assertTrue(refused("internal/s.csv", "uid,sn,accounts", "a3,Bad,sf:001000000000001")
                .contains("not in the directory"));
        assertTrue(refused("internal/s.csv", "uid,sn,features", "a4,Bad,cn=claims,x").contains("is a DN"));
        assertEquals(0, entra.graph.userCount());
    }

    @Test
    void anInactiveRowDisablesThePersonAndAnActiveOneEnablesThem() throws Exception {
        load("members/m.csv", "uid,sn,mail,active", "m1,One,one@example.com,true");
        load("members/m.csv", "uid,sn,active", "m1,One,false");
        assertFalse(entra.graph.user(entra.user("m1")).path("accountEnabled").asBoolean());
        assertNotNull(entra.value("m1", EXT + "acmeDeactivated"));
        load("members/m.csv", "uid,sn,active", "m1,One,true");
        assertTrue(entra.graph.user(entra.user("m1")).path("accountEnabled").asBoolean());
        assertNull(entra.value("m1", EXT + "acmeDeactivated"));
    }

    @Test
    void anEmptyEmailKeepsTheAddressTheySignInWith() throws Exception {
        load("members/m.csv", "uid,sn,mail", "m1,One,one@example.com");
        final Map<String, Object> report = load("members/m.csv", "uid,sn,mail", "m1,One,");
        assertEquals("one@example.com", entra.value("m1", "mail"));
        assertTrue(String.valueOf(report.get("warnings")).contains("keeps one@example.com"));
        assertTrue(String.valueOf(load("members/m.csv", "uid,sn", "m2,Two").get("warnings"))
                .contains("cannot sign in"));
    }

    @Test
    void leavesPeopleOfOtherSourcesAndTypesAlone() {
        entra.graph.putUser(Map.of("userPrincipalName", "hand@acmetest.onmicrosoft.com", EXT + "uid", "hand",
                EXT + "acmeUserType", "member", EXT + "acmeSource", "manual", "surname", "Made"));
        entra.graph.putUser(Map.of("userPrincipalName", "a.b@acmetest.onmicrosoft.com", EXT + "uid", "a b",
                EXT + "acmeUserType", "member", EXT + "acmeSource", "csv"));
        assertTrue(refused("members/m.csv", "uid,sn", "hand,New").contains("created by hand"));
        assertTrue(refused("other/o.csv", "uid,sn", "hand,New").contains("person of type member"));
        assertEquals("Made", entra.value("hand", "surname"));
    }

    @Test
    void twoUidsThatMakeTheSameSignInNameDoNotMix() throws Exception {
        load("members/m.csv", "uid,sn", "a b,One");
        assertTrue(refused("members/m.csv", "uid,sn", "a_b,Two").contains("already used by a b"));
        assertEquals("One", entra.value("a b", "surname"));
    }

    @Test
    void aTakenEmailFailsOnlyItsRow() {
        final String message = refused("members/m.csv", "uid,sn,mail", "m1,One,same@example.com",
                "m2,Two,SAME@example.com", "m3,Three,three@example.com");
        assertTrue(message.contains("line 3: Someone already signs in with SAME@example.com"), message);
        assertNull(entra.user("m2"));
        assertNotNull(entra.user("m3"));
    }

    @Test
    void theOldPerFeedSourcesStillCountAsCsv() throws Exception {
        entra.graph.putUser(Map.of("userPrincipalName", "m4@acmetest.onmicrosoft.com", EXT + "uid", "m4",
                EXT + "acmeUserType", "member", EXT + "acmeSource", "csv-members"));
        load("members/m.csv", "uid,sn,cn", "m4,Four,New Name");
        assertEquals("csv", entra.value("m4", EXT + "acmeSource"));
        assertEquals("New Name", entra.value("m4", "displayName"));
    }

    @Test
    void membersStillHoldPolicyNumbersOnly() {
        assertTrue(refused("members/m.csv", "uid,sn,accounts", "m2,Two,client:100234").contains("policy numbers only"));
        assertEquals(List.of(), List.copyOf(entra.graph.membersOf(entra.group("100234"))));
    }
}
