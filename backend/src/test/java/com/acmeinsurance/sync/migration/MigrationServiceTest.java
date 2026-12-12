package com.acmeinsurance.sync.migration;

import static com.acmeinsurance.common.testsupport.EntraSyncFixture.EXT;
import static com.acmeinsurance.common.testsupport.TestDirectory.AGENTS;
import static com.acmeinsurance.common.testsupport.TestDirectory.CLIENTS;
import static com.acmeinsurance.common.testsupport.TestDirectory.FEATURES;
import static com.acmeinsurance.common.testsupport.TestDirectory.INTERNAL;
import static com.acmeinsurance.common.testsupport.TestDirectory.MEMBERS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.testsupport.EntraSyncFixture;
import com.acmeinsurance.common.testsupport.FakeGraph;
import com.acmeinsurance.common.testsupport.TestDirectory;
import com.acmeinsurance.common.testsupport.TestEntraConfig;
import com.acmeinsurance.sync.ldap.LdapDirectory;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;

/** The migration report, on an in-memory OpenLDAP and a fake tenant. */
class MigrationServiceTest {

    private TestDirectory ldap;
    private LdapDirectory dir;
    private FakeGraph graph;

    @BeforeEach
    void setUp() throws Exception {
        ldap = new TestDirectory(TestDirectory.ALL_SAMPLES);
        for (final var e : ldap.server().search("ou=people," + TestDirectory.BASE,
                com.unboundid.ldap.sdk.SearchScope.SUB, "(objectClass=acmeUser)").getSearchEntries()) {
            ldap.server().delete(e.getDN());
        }
        dir = new LdapDirectory(ldap.pool(), false);
        graph = new FakeGraph();
        graph.role("claims.view-claims", "View claims");
    }

    @AfterEach
    void tearDown() {
        dir.close();
        ldap.close();
        graph.close();
    }

    private MigrationService service(final EntraConfig entra) {
        final GraphClient client = new GraphClient(new GraphClient.Settings(graph.tokenUrl(), graph.graphUrl(),
                entra.graphScope(), FakeGraph.CLIENT_ID, FakeGraph.CLIENT_SECRET), new ObjectMapper());
        final EntraTenant tenant = new EntraTenant(client, entra);
        return new MigrationService(EntraSyncFixture.config(Map.of()), () -> dir, entra, tenant,
                new EntraObjects(client, entra, tenant));
    }

    private MigrationReport report() {
        return service(new TestEntraConfig(graph)).report();
    }

    private void person(final String uid, final String container, final String type, final String... more)
            throws Exception {
        final List<String> ldif = new ArrayList<>(List.of("dn: uid=" + uid + "," + container,
                "objectClass: inetOrgPerson", "objectClass: acmeUser", "objectClass: acmeFeatureAccess",
                "uid: " + uid, "cn: " + uid, "sn: " + uid, "acmeUserType: " + type));
        if ("member".equals(type)) {
            ldif.add("objectClass: acmeMemberAccess");
        } else {
            ldif.add("objectClass: acmeAccountAccess");
        }
        ldif.addAll(List.of(more));
        ldap.add(ldif.toArray(String[]::new));
    }

    private static MigrationReport.Person of(final MigrationReport r, final String uid) {
        return r.people().stream().filter(p -> p.uid().equals(uid)).findFirst().orElseThrow();
    }

    private static List<String> problems(final MigrationReport r, final String uid) {
        return of(r, uid).problems().stream().map(MigrationReport.Finding::code).toList();
    }

    @Test
    void someoneWithTheirOwnAddressIsReady() throws Exception {
        person("ann", MEMBERS, "member", "mail: ann@acme-mail.net", "acmePolicyNumber: PA-1",
                "acmePolicyNumber: HO-2");
        final MigrationReport r = report();
        assertEquals(1, r.total());
        assertEquals(1, r.ready());
        assertTrue(r.entraChecked());
        assertEquals(2, of(r, "ann").policies());
        assertFalse(of(r, "ann").inEntra());
        assertEquals(List.of(), of(r, "ann").notes());
    }

    @Test
    void findsMissingSharedAndUndeliverableAddresses() throws Exception {
        person("none", MEMBERS, "member");
        person("one", MEMBERS, "member", "mail: family@acme-mail.net");
        person("two", AGENTS, "agent", "mail: Family@Acme-Mail.net");
        person("sample", MEMBERS, "member", "mail: sample@example.com");
        person("local", MEMBERS, "member", "mail: x@localhost");
        person("half", MEMBERS, "member", "mail: half@nodot");
        final MigrationReport r = report();
        assertEquals(0, r.ready());
        assertEquals(List.of("no-email"), problems(r, "none"));
        assertEquals(List.of("shared-email"), problems(r, "one"));
        assertEquals(List.of("shared-email"), problems(r, "two"));
        assertTrue(of(r, "one").problems().getFirst().message().contains("address of two"));
        assertEquals(List.of("undeliverable-email"), problems(r, "sample"));
        assertEquals(List.of("undeliverable-email"), problems(r, "local"));
        assertEquals(List.of("invalid-email"), problems(r, "half"));
    }

    @Test
    void comparesWithThePeopleInEntra() throws Exception {
        graph.putUser(Map.of("userPrincipalName", "admin@acmetest.onmicrosoft.com", "otherMails",
                List.of("boss@acme-mail.net")));
        graph.putUser(Map.of("userPrincipalName", "ann@acmetest.onmicrosoft.com", EXT + "uid", "ann",
                EXT + "acmeUserType", "member", "identities", List.of(Map.of("signInType", "emailAddress",
                        "issuer", "x", "issuerAssignedId", "ann@acme-mail.net"))));
        graph.putUser(Map.of("userPrincipalName", "kim@acmetest.onmicrosoft.com", EXT + "uid", "kim",
                EXT + "acmeUserType", "internal", "mail", "kim@acme-mail.net"));
        person("ann", MEMBERS, "member", "mail: ann@acme-mail.net");
        person("bob", MEMBERS, "member", "mail: boss@acme-mail.net");
        person("cat", MEMBERS, "member", "mail: kim@acme-mail.net");
        person("kim", MEMBERS, "member", "mail: kim2@acme-mail.net");
        final MigrationReport r = report();
        assertTrue(of(r, "ann").inEntra());
        assertEquals(List.of(), problems(r, "ann"));
        assertEquals(List.of("email-in-entra"), problems(r, "bob"));
        assertTrue(of(r, "bob").problems().getFirst().message().contains("admin@acmetest"));
        assertEquals(List.of("email-in-entra"), problems(r, "cat"));
        assertEquals(List.of("other-kind-in-entra"), problems(r, "kim"));
        assertEquals(1, r.ready());
    }

    @Test
    void findsUidsThatWouldShareASignInName() throws Exception {
        person("a b", MEMBERS, "member", "mail: a@acme-mail.net");
        person("a_b", MEMBERS, "member", "mail: b@acme-mail.net");
        final MigrationReport r = report();
        assertEquals(List.of("name-clash"), problems(r, "a b"));
        assertEquals(List.of("name-clash"), problems(r, "a_b"));
    }

    @Test
    void notesWhatWouldChangeOnTheWay() throws Exception {
        person("kim", INTERNAL, "internal", "mail: kim@acme-mail.net", "mail: kim2@acme-mail.net",
                "acmeFeatureDN: cn=claims," + FEATURES, "acmeFeatureDN: cn=read-quotes,cn=quoting," + FEATURES,
                "acmeAccountDN: cn=100234," + CLIENTS);
        ldap.server().modify("uid=kim," + INTERNAL, new com.unboundid.ldap.sdk.Modification(
                com.unboundid.ldap.sdk.ModificationType.ADD, "pwdAccountLockedTime", "000001010000Z"));
        final MigrationReport.Person kim = of(report(), "kim");
        assertEquals(List.of(), kim.problems());
        assertEquals(List.of("several-emails", "unknown-feature"),
                kim.notes().stream().map(MigrationReport.Finding::code).toList());
        assertTrue(kim.notes().get(1).message().contains("read-quotes"));
        assertTrue(kim.disabled());
        assertEquals(1, kim.accounts());
        assertEquals(2, kim.features());
    }

    @Test
    void countsTheAccountsOfBoth() {
        graph.putGroup(Map.of("displayName", "C1", EXT + "cn", "C1", EXT + "acmeAccountLevel", "client"));
        final MigrationReport.Accounts clients = report().accounts().stream()
                .filter(a -> a.kind().equals("client")).findFirst().orElseThrow();
        assertEquals(2, clients.ldap());
        assertEquals(1, clients.entra());
    }

    @Test
    void withoutATenantItStillChecksOpenLdap() throws Exception {
        person("none", MEMBERS, "member", "acmeFeatureDN: cn=claims," + FEATURES);
        final EntraConfig unset = new SmallRyeConfigBuilder().withMapping(EntraConfig.class)
                .withSources(new PropertiesConfigSource(Map.of("entra.tenant-id", ""), "test", 500))
                .build().getConfigMapping(EntraConfig.class);
        final MigrationReport r = service(unset).report();
        assertFalse(r.entraChecked());
        assertNull(r.accounts().getFirst().entra());
        assertEquals(List.of("no-email"), problems(r, "none"));
        assertEquals(List.of(), of(r, "none").notes());
        assertEquals(0, graph.writes());
    }

    @Test
    void writesNothing() throws Exception {
        person("ann", MEMBERS, "member", "mail: ann@acme-mail.net");
        report();
        assertEquals(0, graph.writes());
    }
}
