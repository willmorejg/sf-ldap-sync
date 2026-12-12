package com.acmeinsurance.sync.migration;

import static com.acmeinsurance.common.Constants.ACME_ACCOUNT_DN;
import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_FEATURE_DN;
import static com.acmeinsurance.common.Constants.ACME_POLICY_NUMBER;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_USER_TYPE;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.KIND_AGENCY;
import static com.acmeinsurance.common.Constants.KIND_AGREEMENT;
import static com.acmeinsurance.common.Constants.KIND_BOOK;
import static com.acmeinsurance.common.Constants.KIND_CLIENT;
import static com.acmeinsurance.common.Constants.KIND_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.OBJECT_CLASS;
import static com.acmeinsurance.common.Constants.OC_ACME_AGENCY_ACCOUNT;
import static com.acmeinsurance.common.Constants.OC_ACME_AGREEMENT_ACCOUNT;
import static com.acmeinsurance.common.Constants.OC_ACME_BOOK_ACCOUNT;
import static com.acmeinsurance.common.Constants.OC_ACME_CLIENT_ACCOUNT;
import static com.acmeinsurance.common.Constants.OC_ACME_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.Constants.OC_ACME_USER;
import static com.acmeinsurance.common.Constants.PERMANENT_LOCK;
import static com.acmeinsurance.common.Constants.PWD_ACCOUNT_LOCKED_TIME;
import static com.acmeinsurance.common.Constants.UID;
import static com.acmeinsurance.common.graph.EntraObjects.text;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.ldap.LdapDirectory;
import com.acmeinsurance.sync.migration.MigrationChecks.EntraPerson;
import com.acmeinsurance.sync.migration.MigrationChecks.LdapPerson;
import com.fasterxml.jackson.databind.JsonNode;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.RDN;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/**
 * Step 5 of the move to Entra ID (docs/entra.md): reads OpenLDAP and the tenant, whatever DIRECTORY is, and reports
 * what would stop people signing in after a copy. It only reads.
 */
@ApplicationScoped
@Named("migration")
public class MigrationService {

    /** Kinds of account, parents first, and the object class of each in OpenLDAP. */
    private static final List<Map.Entry<String, String>> ACCOUNT_CLASSES = List.of(
            Map.entry(KIND_AGENCY, OC_ACME_AGENCY_ACCOUNT), Map.entry(KIND_AGREEMENT, OC_ACME_AGREEMENT_ACCOUNT),
            Map.entry(KIND_BOOK, OC_ACME_BOOK_ACCOUNT), Map.entry(KIND_CLIENT, OC_ACME_CLIENT_ACCOUNT),
            Map.entry(KIND_UNDERWRITING_COMPANY, OC_ACME_UNDERWRITING_COMPANY));
    /** LDAP attribute list entry: no attributes, only the DN (RFC 4511). */
    private static final String NO_ATTRIBUTES = "1.1";
    private static final String NOT_READABLE = "ldap_unavailable";

    private final SyncConfig cfg;
    private final Supplier<LdapDirectory> ldap;
    private final EntraConfig entra;
    private final EntraTenant tenant;
    private final EntraObjects objects;

    @Inject
    public MigrationService(final SyncConfig cfg, final Instance<LdapDirectory> ldap, final EntraConfig entra,
                            final EntraTenant tenant, final EntraObjects objects) {
        this(cfg, ldap::get, entra, tenant, objects);
    }

    MigrationService(final SyncConfig cfg, final Supplier<LdapDirectory> ldap, final EntraConfig entra,
                     final EntraTenant tenant, final EntraObjects objects) {
        this.cfg = cfg;
        this.ldap = ldap;
        this.entra = entra;
        this.tenant = tenant;
        this.objects = objects;
    }

    /** GET /api/migration/report */
    public MigrationReport report() {
        final boolean checkEntra = set(entra.tenantId()) && set(entra.domain()) && set(entra.clientId())
                && set(entra.clientSecret()) && set(entra.apiAppId());
        final List<LdapPerson> people;
        final List<MigrationReport.Accounts> accounts = new ArrayList<>();
        try {
            final LdapDirectory dir = ldap.get();
            people = people(dir);
            for (final Map.Entry<String, String> c : ACCOUNT_CLASSES) {
                final Integer inEntra = checkEntra ? Integer.valueOf(groups(c.getKey())) : null;
                accounts.add(new MigrationReport.Accounts(c.getKey(), count(dir, c), inEntra));
            }
        } catch (final LDAPException e) {
            throw new ApiException(503, NOT_READABLE, "OpenLDAP cannot be read: " + e.getMessage());
        }
        final MigrationChecks checks = new MigrationChecks(people, checkEntra ? entraPeople() : List.of(),
                checkEntra ? objects::upn : EntraObjects::nickname, f -> !checkEntra || hasRole(f));
        final List<MigrationReport.Person> checked = people.stream().map(checks::check)
                .sorted(Comparator.comparing((MigrationReport.Person p) -> p.problems().isEmpty())
                        .thenComparing(MigrationReport.Person::uid, String.CASE_INSENSITIVE_ORDER)).toList();
        final int ready = (int) checked.stream().filter(p -> p.problems().isEmpty()).count();
        return new MigrationReport(Instant.now().toString(), checkEntra, checked.size(), ready, accounts, checked);
    }

    // ---- OpenLDAP -----------------------------------------------------------------

    private List<LdapPerson> people(final LdapDirectory dir) throws LDAPException {
        return dir.searchAll(cfg.ldap().peopleDn(), SearchScope.SUB,
                Filter.createEqualityFilter(OBJECT_CLASS, OC_ACME_USER), UID, CN, MAIL, ACME_USER_TYPE, ACME_SOURCE,
                ACME_DEACTIVATED, PWD_ACCOUNT_LOCKED_TIME, ACME_FEATURE_DN, ACME_ACCOUNT_DN, ACME_POLICY_NUMBER)
                .stream().map(MigrationService::person).toList();
    }

    private static LdapPerson person(final SearchResultEntry e) {
        return new LdapPerson(e.getAttributeValue(UID), e.getAttributeValue(CN), e.getAttributeValue(ACME_USER_TYPE),
                values(e, MAIL), e.getAttributeValue(ACME_SOURCE),
                e.hasAttribute(ACME_DEACTIVATED) || PERMANENT_LOCK.equals(e.getAttributeValue(PWD_ACCOUNT_LOCKED_TIME)),
                values(e, ACME_FEATURE_DN), values(e, ACME_ACCOUNT_DN).size(), values(e, ACME_POLICY_NUMBER).size());
    }

    private int count(final LdapDirectory dir, final Map.Entry<String, String> kind) throws LDAPException {
        final String base = KIND_UNDERWRITING_COMPANY.equals(kind.getKey()) ? cfg.ldap().underwritingCompaniesDn()
                : cfg.ldap().accountsDn();
        return dir.searchAll(base, SearchScope.SUB, Filter.createEqualityFilter(OBJECT_CLASS, kind.getValue()),
                NO_ATTRIBUTES).size();
    }

    private static List<String> values(final SearchResultEntry e, final String attr) {
        final String[] v = e.getAttributeValues(attr);
        return v == null ? List.of() : List.of(v);
    }

    // ---- Entra ----------------------------------------------------------------------

    private List<EntraPerson> entraPeople() {
        return objects.usersWithAddresses().stream().map(u -> new EntraPerson(text(u, tenant.ext(UID)),
                text(u, EntraObjects.UPN), text(u, tenant.ext(ACME_USER_TYPE)), EntraObjects.addresses(u))).toList();
    }

    private int groups(final String level) {
        return objects.groups(tenant.ext(EXT_ACCOUNT_LEVEL) + EntraObjects.EQ + GraphClient.literal(level),
                Integer.MAX_VALUE).size();
    }

    /** cn=view-claims,cn=claims,ou=features,... is the role claims.view-claims; cn=claims,... all of claims.*. */
    private boolean hasRole(final String featureDn) {
        try {
            final RDN[] rdns = new DN(featureDn).getRDNs();
            final int depth = rdns.length - new DN(cfg.ldap().featuresDn()).getRDNs().length;
            return switch (depth) {
                case 1 -> !tenant.roles(rdns[0].getAttributeValues()[0], null).isEmpty();
                case 2 -> !tenant.roles(rdns[1].getAttributeValues()[0], rdns[0].getAttributeValues()[0]).isEmpty();
                default -> false;
            };
        } catch (final LDAPException _) {
            return false;
        }
    }

    private static boolean set(final Optional<String> v) {
        return v.filter(s -> !s.isBlank()).isPresent();
    }
}
