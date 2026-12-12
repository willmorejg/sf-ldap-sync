package com.acmeinsurance.sync.ldap;

import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_UNDERWRITING_COMPANY_DN;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.OBJECT_CLASS;
import static com.acmeinsurance.common.Constants.OC_ACME_ACCOUNT_ACCESS;
import static com.acmeinsurance.common.Constants.OC_ACME_FEATURE_ACCESS;
import static com.acmeinsurance.common.Constants.OC_ACME_SYNC_MANAGED;
import static com.acmeinsurance.common.Constants.OC_ACME_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.Constants.OC_ACME_USER;
import static com.acmeinsurance.common.Constants.OC_INET_ORG_PERSON;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;
import static com.acmeinsurance.common.Constants.USER_TYPE_AGENT;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_ADOPTED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_CREATED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_DELETED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_MOVED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_RENAMED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UNCHANGED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UPDATED;
import static com.acmeinsurance.sync.core.SyncReport.SCOPE_ACCOUNTS;
import static com.acmeinsurance.sync.core.SyncReport.key;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.acmeinsurance.common.ldap.DnUtil;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.SyncTargetException;
import com.acmeinsurance.sync.core.AccountLevel;
import com.acmeinsurance.sync.core.AccountNode;
import com.acmeinsurance.sync.core.AccountTreePlanner;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SafetyGuard;
import com.acmeinsurance.sync.core.SyncReport;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;

/**
 * One Salesforce run against OpenLDAP: agencies, agreements and books are the tree under ou=agencies, agents the
 * entries under ou=agents, with acmeAccountDN grants pointing into that tree.
 */
final class LdapSalesforceRun implements SyncTarget.SalesforceRun {

    /** Starts every message about one account record. */
    private static final String ACCOUNT = "account ";
    private static final String[] ACCOUNT_ATTRS = {OBJECT_CLASS, CN, DISPLAY_NAME, ACME_SALESFORCE_ID, ACME_SOURCE,
        ACME_UNDERWRITING_COMPANY_DN};

    private final SyncConfig cfg;
    private final LdapDirectory dir;
    private final SyncReport r;

    LdapSalesforceRun(final SyncConfig cfg, final LdapDirectory dir, final SyncReport r) {
        this.cfg = cfg;
        this.dir = dir;
        this.r = r;
    }

    @Override
    public void accounts(final AccountTreePlanner.Plan plan, final int sourceRows) {
        try {
            syncAccounts(plan, sourceRows);
        } catch (final LDAPException e) {
            throw new SyncTargetException(e.getExceptionMessage(), e);
        }
    }

    @Override
    public Map<String, String> accountIndex() {
        try {
            final Map<String, String> dns = new HashMap<>();
            for (final SearchResultEntry e : dir.searchAll(cfg.ldap().agenciesDn(), SearchScope.SUB,
                    Filter.createPresenceFilter(ACME_SALESFORCE_ID), ACME_SALESFORCE_ID)) {
                dns.put(e.getAttributeValue(ACME_SALESFORCE_ID), e.getDN());
            }
            return dns;
        } catch (final LDAPException e) {
            throw new SyncTargetException(e.getExceptionMessage(), e);
        }
    }

    @Override
    public void agents(final List<PersonSpec> people, final int sourceRows) {
        try {
            syncAgents(people, sourceRows);
        } catch (final LDAPException e) {
            throw new SyncTargetException(e.getExceptionMessage(), e);
        }
    }

    // ---- agencies, agreements, books ---------------------------------------

    private void syncAccounts(final AccountTreePlanner.Plan plan, final int sourceRows) throws LDAPException {
        final String base = cfg.ldap().agenciesDn();
        // Underwriting company name (lower case) to DN; null when the sync does not manage them.
        final Map<String, String> companies = cfg.accounts().underwritingCompanyField().isPresent()
                ? loadUnderwritingCompanies() : null;

        final Set<String> failed = new HashSet<>();
        for (final AccountLevel level : AccountLevel.values()) {
            // Re-read each level so DNs reflect any parent renames or moves just made.
            final Map<String, SearchResultEntry> existing = indexBySalesforceId(
                    dir.searchAll(base, SearchScope.SUB, Filter.createPresenceFilter(ACME_SALESFORCE_ID),
                            ACCOUNT_ATTRS));
            for (final AccountTreePlanner.Planned p : plan.ordered()) {
                if (p.node().level() == level && !writeAccount(p, existing.get(p.node().sfId()), companies,
                        failed)) {
                    failed.add(p.node().sfId());
                }
            }
        }
        removeAccounts(base, plan.seenIds(), sourceRows);
    }

    /**
     * @param failed records not written so far; a record under one of them is skipped
     * @return false if the record was not written (its children are then skipped)
     */
    private boolean writeAccount(final AccountTreePlanner.Planned p,
                                 final SearchResultEntry existing, final Map<String, String> companies,
                                 final Set<String> failed) {
        final String id = p.node().sfId();
        if (p.node().parentSfId() != null && failed.contains(p.node().parentSfId())) {
            r.error(ACCOUNT + id + ": skipped because its parent could not be written");
            return false;
        }
        try {
            return upsertAccount(p, existing, companies);
        } catch (final LDAPException e) {
            r.error(ACCOUNT + id + " at " + p.dn() + ": " + e.getExceptionMessage());
            return false;
        }
    }

    /** @return false if the record could not be written (its children are then skipped) */
    private boolean upsertAccount(final AccountTreePlanner.Planned p,
                                  final SearchResultEntry existing, final Map<String, String> companies)
            throws LDAPException {
        final var n = p.node();
        if (existing == null) {
            final SearchResultEntry atDn = dir.get(p.dn(), ACCOUNT_ATTRS);
            if (atDn != null) {
                return adoptAccount(p, atDn, companies);
            }
            createAccount(p, companies);
            return true;
        }

        final String owner = existing.getAttributeValue(ACME_SOURCE);
        if (!SOURCE_SALESFORCE.equalsIgnoreCase(owner)) {
            r.error(ACCOUNT + n.sfId() + ": " + existing.getDN() + " is owned by '" + owner
                    + "', not the Salesforce sync");
            return false;
        }
        if (!existing.hasObjectClass(n.level().objectClass())) {
            r.error(ACCOUNT + n.sfId() + ": record type changed to " + n.level().label() + "; delete "
                    + existing.getDN() + " and the next run recreates it");
            return false;
        }
        updateAccount(p, existing, companies);
        return true;
    }

    private void createAccount(final AccountTreePlanner.Planned p,
                               final Map<String, String> companies)
            throws LDAPException {
        final var n = p.node();
        final Entry e = new Entry(p.dn());
        e.addAttribute(OBJECT_CLASS, n.level().objectClass(), OC_ACME_SYNC_MANAGED);
        e.addAttribute(CN, n.cn());
        e.addAttribute(ACME_SALESFORCE_ID, n.sfId());
        e.addAttribute(ACME_SOURCE, SOURCE_SALESFORCE);
        if (n.displayName() != null) {
            e.addAttribute(DISPLAY_NAME, n.displayName());
        }
        final Modification company = underwritingCompanyChange(n, null, companies);
        if (company != null) {
            e.addAttribute(company.getAttribute());
        }
        dir.add(e);
        r.inc(key(SCOPE_ACCOUNTS, COUNT_CREATED));
    }

    /** Renames or moves an account the sync owns to where the plan puts it, then brings its attributes up to date. */
    private void updateAccount(final AccountTreePlanner.Planned p,
                               final SearchResultEntry existing, final Map<String, String> companies)
            throws LDAPException {
        final var n = p.node();
        String dn = existing.getDN();
        if (!DnUtil.sameDn(dn, p.dn())) {
            final DN target = new DN(p.dn());
            final boolean parentChanged = !DnUtil.sameDn(existing.getParentDNString(), p.parentDn());
            dir.modifyDn(dn, target.getRDNString(), parentChanged ? p.parentDn() : null);
            r.inc(key(SCOPE_ACCOUNTS, parentChanged ? COUNT_MOVED : COUNT_RENAMED));
            dn = p.dn();
        }
        final List<Modification> mods = new ArrayList<>();
        final String haveName = existing.getAttributeValue(DISPLAY_NAME);
        if (n.displayName() == null ? haveName != null : !n.displayName().equals(haveName)) {
            mods.add(n.displayName() == null
                    ? new Modification(ModificationType.DELETE, DISPLAY_NAME)
                    : new Modification(ModificationType.REPLACE, DISPLAY_NAME, n.displayName()));
        }
        final Modification company = underwritingCompanyChange(n,
                existing.getAttributeValue(ACME_UNDERWRITING_COMPANY_DN), companies);
        if (company != null) {
            mods.add(company);
        }
        if (!mods.isEmpty()) {
            dir.modify(dn, mods);
            r.inc(key(SCOPE_ACCOUNTS, COUNT_UPDATED));
        } else {
            r.inc(key(SCOPE_ACCOUNTS, COUNT_UNCHANGED));
        }
    }

    private boolean adoptAccount(final AccountTreePlanner.Planned p,
                                 final SearchResultEntry atDn, final Map<String, String> companies)
            throws LDAPException {
        final var n = p.node();
        final String otherId = atDn.getAttributeValue(ACME_SALESFORCE_ID);
        if (otherId != null) {
            r.error(ACCOUNT + n.sfId() + ": " + p.dn() + " already holds Salesforce record " + otherId
                    + " (two records share cn '" + n.cn() + "' under the same parent?)");
            return false;
        }
        if (!cfg.safety().adoptUnowned()) {
            r.error(ACCOUNT + n.sfId() + ": " + p.dn() + " was created by hand; set "
                    + "sync.safety.adopt-unowned=true to let the sync take it over");
            return false;
        }
        if (!atDn.hasObjectClass(n.level().objectClass())) {
            r.error(ACCOUNT + n.sfId() + ": " + p.dn() + " is not a " + n.level().objectClass());
            return false;
        }
        final List<Modification> mods = new ArrayList<>();
        if (!atDn.hasObjectClass(OC_ACME_SYNC_MANAGED)) {
            mods.add(new Modification(ModificationType.ADD, OBJECT_CLASS, OC_ACME_SYNC_MANAGED));
        }
        mods.add(new Modification(ModificationType.REPLACE, ACME_SALESFORCE_ID, n.sfId()));
        mods.add(new Modification(ModificationType.REPLACE, ACME_SOURCE, SOURCE_SALESFORCE));
        if (n.displayName() != null) {
            mods.add(new Modification(ModificationType.REPLACE, DISPLAY_NAME, n.displayName()));
        }
        final Modification company = underwritingCompanyChange(n,
                atDn.getAttributeValue(ACME_UNDERWRITING_COMPANY_DN), companies);
        if (company != null) {
            mods.add(company);
        }
        dir.modify(p.dn(), mods);
        r.inc(key(SCOPE_ACCOUNTS, COUNT_ADOPTED));
        return true;
    }

    /**
     * The change that gives an agreement the underwriting company Salesforce names.
     *
     * @param have      the agreement's current acmeUnderwritingCompanyDN, or null
     * @param companies company name (lower case) to DN; null when the sync does not
     *                  manage underwriting companies
     * @return null when nothing changes: not an agreement, not managed, already
     *         right, or a company that is not in the directory (reported as an
     *         error; the current value stays)
     */
    private Modification underwritingCompanyChange(final AccountNode n, final String have,
                                                   final Map<String, String> companies) {
        if (companies == null || n.level() != AccountLevel.AGREEMENT) {
            return null;
        }
        if (n.underwritingCompany() == null) {
            return have == null ? null : new Modification(ModificationType.DELETE, ACME_UNDERWRITING_COMPANY_DN);
        }
        final String want = companies.get(n.underwritingCompany().toLowerCase(Locale.ROOT));
        if (want == null) {
            r.error("agreement " + n.sfId() + " (" + n.cn() + "): underwriting company '" + n.underwritingCompany()
                    + "' is not under " + cfg.ldap().underwritingCompaniesDn());
            return null;
        }
        return have != null && DnUtil.sameDn(have, want)
                ? null : new Modification(ModificationType.REPLACE, ACME_UNDERWRITING_COMPANY_DN, want);
    }

    /** Underwriting companies by cn (lower case); they are maintained by hand, the sync only reads them. */
    private Map<String, String> loadUnderwritingCompanies() throws LDAPException {
        final Map<String, String> m = new HashMap<>();
        for (final SearchResultEntry e : dir.searchAll(cfg.ldap().underwritingCompaniesDn(), SearchScope.ONE,
                Filter.createEqualityFilter(OBJECT_CLASS, OC_ACME_UNDERWRITING_COMPANY), CN)) {
            for (final String cn : e.getAttributeValues(CN)) {
                m.put(cn.toLowerCase(Locale.ROOT), e.getDN());
            }
        }
        return m;
    }

    /**
     * Deletes owned entries whose Salesforce record is gone, children first. The
     * refint overlay then removes the deleted DNs from every user's acmeAccountDN.
     */
    private void removeAccounts(final String base, final Set<String> seen,
                                final int sourceRows)
            throws LDAPException {
        final List<SearchResultEntry> owned = dir.searchAll(base, SearchScope.SUB,
                Filter.createANDFilter(Filter.createEqualityFilter(ACME_SOURCE, SOURCE_SALESFORCE),
                        Filter.createPresenceFilter(ACME_SALESFORCE_ID)), ACCOUNT_ATTRS);
        final List<SearchResultEntry> gone = owned.stream()
                .filter(e -> !seen.contains(e.getAttributeValue(ACME_SALESFORCE_ID)))
                .sorted(Comparator.comparingInt((SearchResultEntry e) -> DnUtil.depth(e.getDN())).reversed())
                .toList();
        final var refusal = SafetyGuard.checkRemoval(sourceRows, owned.size(), gone.size(),
                cfg.safety().maxRemovePercent());
        if (refusal.isPresent()) {
            r.error("accounts not removed: " + refusal.get());
            return;
        }
        for (final SearchResultEntry e : gone) {
            try {
                dir.delete(e.getDN());
                r.inc(key(SCOPE_ACCOUNTS, COUNT_DELETED));
            } catch (final LDAPException ex) {
                final String why = LdapDirectory.isResult(ex, ResultCode.NOT_ALLOWED_ON_NONLEAF)
                        ? "it still has child entries the sync does not own"
                        : ex.getExceptionMessage();
                r.error(ACCOUNT + e.getDN() + " is gone from Salesforce but was not deleted: " + why);
            }
        }
    }

    private static Map<String, SearchResultEntry> indexBySalesforceId(final List<SearchResultEntry> entries) {
        final Map<String, SearchResultEntry> m = new HashMap<>();
        for (final SearchResultEntry e : entries) {
            m.put(e.getAttributeValue(ACME_SALESFORCE_ID), e);
        }
        return m;
    }

    // ---- brokers and agents ------------------------------------------------

    private void syncAgents(final List<PersonSpec> people, final int sourceRows) throws LDAPException {
        final SyncConfig.Agents ag = cfg.agents();
        final String agencies = cfg.ldap().agenciesDn();
        final PersonWriter writer = new PersonWriter(dir, cfg.ldap().peopleDn());
        final var profile = new PersonWriter.Profile(SOURCE_SALESFORCE, USER_TYPE_AGENT, ag.ou(),
                // acmeFeatureAccess lets special agents be given feature grants by hand (never by the sync)
                List.of(OC_INET_ORG_PERSON, OC_ACME_USER, OC_ACME_ACCOUNT_ACCESS, OC_ACME_FEATURE_ACCESS),
                ag.passwordPolicy(),
                dn -> DnUtil.isUnder(dn, agencies), ag.pruneGrants(), cfg.safety().adoptUnowned());

        final Set<String> seen = new HashSet<>();
        for (final PersonSpec spec : people) {
            seen.add(spec.sfId());
            try {
                writer.upsert(spec, profile, r);
            } catch (final LDAPException e) {
                r.error("agent " + spec.uid() + " (" + spec.sfId() + "): " + e.getExceptionMessage());
            }
        }

        // Agents who are no longer returned (deactivated or filtered out in Salesforce) are locked, not deleted.
        final List<SearchResultEntry> owned = dir.searchAll(ag.ou(), SearchScope.ONE,
                Filter.createANDFilter(Filter.createEqualityFilter(ACME_SOURCE, SOURCE_SALESFORCE),
                        Filter.createPresenceFilter(ACME_SALESFORCE_ID)), PersonWriter.getReadAttrs());
        final List<SearchResultEntry> gone = owned.stream()
                .filter(e -> !seen.contains(e.getAttributeValue(ACME_SALESFORCE_ID))
                        && !e.hasAttribute(ACME_DEACTIVATED))
                .toList();
        final var refusal = SafetyGuard.checkRemoval(sourceRows, owned.size(), gone.size(),
                cfg.safety().maxRemovePercent());
        if (refusal.isPresent()) {
            r.error("agents not deactivated: " + refusal.get());
            return;
        }
        for (final SearchResultEntry e : gone) {
            try {
                writer.deactivate(e, profile, r);
            } catch (final LDAPException ex) {
                r.error("agent " + e.getDN() + ": " + ex.getExceptionMessage());
            }
        }
    }
}
