package com.acmeinsurance.sync.ldap;

import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.OC_ACME_ACCOUNT_ACCESS;
import static com.acmeinsurance.common.Constants.OC_ACME_FEATURE_ACCESS;
import static com.acmeinsurance.common.Constants.OC_ACME_MEMBER_ACCESS;
import static com.acmeinsurance.common.Constants.OC_ACME_USER;
import static com.acmeinsurance.common.Constants.OC_INET_ORG_PERSON;
import static com.acmeinsurance.common.Constants.RDN_INTERNAL;
import static com.acmeinsurance.common.Constants.RDN_MEMBERS;
import static com.acmeinsurance.common.Constants.RDN_OTHER;
import static com.acmeinsurance.common.Constants.REF_CLIENT_PREFIX;
import static com.acmeinsurance.common.Constants.REF_SALESFORCE_PREFIX;
import static com.acmeinsurance.common.Constants.SOURCE_CSV;
import static com.acmeinsurance.common.Constants.USER_TYPE_INTERNAL;
import static com.acmeinsurance.common.Constants.USER_TYPE_MEMBER;
import static com.acmeinsurance.common.Constants.USER_TYPE_OTHER;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.SyncTargetException;
import com.acmeinsurance.sync.core.CsvRowMapper;
import com.acmeinsurance.sync.core.Dns;
import com.acmeinsurance.sync.core.FeatureRef;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SalesforceIds;
import com.acmeinsurance.sync.core.SyncReport;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;

/** One CSV file's people in OpenLDAP: an entry in the user type's ou, its grants as DNs. */
final class LdapCsvFeed implements SyncTarget.PeopleFeed {

    /** A reference containing "=" is a DN, not a name. */
    private static final String DN_MARKER = "=";

    private final SyncConfig cfg;
    private final LdapDirectory dir;
    private final SyncReport r;
    private final PersonWriter writer;
    private final PersonWriter.Profile profile;
    private final AccountIndex accounts = new AccountIndex();

    LdapCsvFeed(final SyncConfig cfg, final LdapDirectory dir, final String userType, final SyncReport r) {
        this.cfg = cfg;
        this.dir = dir;
        this.r = r;
        this.writer = new PersonWriter(dir, cfg.ldap().peopleDn());
        this.profile = profile(userType);
    }

    @Override
    public void write(final CsvRowMapper.Row row) {
        try {
            PersonSpec spec = row.spec();
            if (row.featureRefs() != null) {
                spec = spec.withFeatureDns(resolveFeatures(row.featureRefs()));
            }
            if (row.accountRefs() != null) {
                spec = spec.withAccountDns(resolve(row.accountRefs(), accounts.forRefs(row.accountRefs())));
            }
            writer.upsert(spec, profile, r);
        } catch (final LDAPException e) {
            throw new SyncTargetException(e.getExceptionMessage(), e);
        }
    }

    private PersonWriter.Profile profile(final String userType) {
        final String people = cfg.ldap().peopleDn();
        final boolean adopt = cfg.safety().adoptUnowned();
        return switch (userType) {
            case USER_TYPE_INTERNAL -> new PersonWriter.Profile(SOURCE_CSV, USER_TYPE_INTERNAL,
                    RDN_INTERNAL + "," + people,
                    List.of(OC_INET_ORG_PERSON, OC_ACME_USER, OC_ACME_FEATURE_ACCESS, OC_ACME_ACCOUNT_ACCESS),
                    cfg.csv().internalPasswordPolicy(), dn -> true, true, adopt);
            case USER_TYPE_MEMBER -> new PersonWriter.Profile(SOURCE_CSV, USER_TYPE_MEMBER,
                    RDN_MEMBERS + "," + people, List.of(OC_INET_ORG_PERSON, OC_ACME_USER, OC_ACME_MEMBER_ACCESS), null,
                    dn -> true, true, adopt);
            case USER_TYPE_OTHER -> new PersonWriter.Profile(SOURCE_CSV, USER_TYPE_OTHER, RDN_OTHER + "," + people,
                    List.of(OC_INET_ORG_PERSON, OC_ACME_USER, OC_ACME_FEATURE_ACCESS, OC_ACME_ACCOUNT_ACCESS,
                            OC_ACME_MEMBER_ACCESS),
                    null, dn -> true, true, adopt);
            default -> throw new IllegalArgumentException("no CSV feed for user type " + userType);
        };
    }

    /**
     * Feature references ({@link FeatureRef}) or full DNs under ou=features, as DNs. The directory's constraint
     * overlay refuses a DN that is not a feature or permission.
     */
    private Set<String> resolveFeatures(final Set<String> refs) {
        final Set<String> dns = new LinkedHashSet<>();
        for (final String ref : refs) {
            if (ref.contains(DN_MARKER)) {
                dns.add(ref);
                continue;
            }
            final FeatureRef f = FeatureRef.parse(ref);
            final String dn = Dns.child(CN, f.feature(), cfg.ldap().featuresDn());
            dns.add(f.permission() == null ? dn : Dns.child(CN, f.permission(), dn));
        }
        return dns;
    }

    /**
     * Grant references: {@code sf:<Salesforce ID>} for an agency/agreement/book,
     * {@code client:<client ID>} for an entry under ou=clients, or a full DN.
     */
    private Set<String> resolve(final Set<String> refs, final Map<String, String> bySfId) {
        final Set<String> dns = new LinkedHashSet<>();
        for (final String ref : refs) {
            if (ref.startsWith(REF_SALESFORCE_PREFIX)) {
                final String id = ref.substring(3).trim();
                final String dn = SalesforceIds.isValid(id) ? bySfId.get(SalesforceIds.to18(id)) : null;
                if (dn == null) {
                    throw new IllegalArgumentException("account " + ref + " is not in the directory");
                }
                dns.add(dn);
            } else if (ref.startsWith(REF_CLIENT_PREFIX)) {
                dns.add(Dns.child(CN, ref.substring(7).trim(), cfg.ldap().clientsDn()));
            } else if (ref.contains(DN_MARKER)) {
                dns.add(ref);
            } else {
                throw new IllegalArgumentException("account reference '" + ref
                        + "' must be sf:<id>, client:<id> or a DN");
            }
        }
        return dns;
    }

    /** Salesforce ID to DN of the synced accounts, read once: the first time a row names an account by its ID. */
    private final class AccountIndex {

        private Map<String, String> bySfId;

        /** The index, or null while no row has named an account by Salesforce ID. */
        Map<String, String> forRefs(final Set<String> refs) throws LDAPException {
            if (bySfId == null && refs.stream().anyMatch(s -> s.startsWith(REF_SALESFORCE_PREFIX))) {
                bySfId = load();
            }
            return bySfId;
        }

        private Map<String, String> load() throws LDAPException {
            final Map<String, String> m = new HashMap<>();
            for (final SearchResultEntry e : dir.searchAll(cfg.ldap().accountsDn(), SearchScope.SUB,
                    Filter.createPresenceFilter(ACME_SALESFORCE_ID), ACME_SALESFORCE_ID)) {
                m.put(e.getAttributeValue(ACME_SALESFORCE_ID), e.getDN());
            }
            return m;
        }
    }
}
