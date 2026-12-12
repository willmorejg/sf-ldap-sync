package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_UNDERWRITING_COMPANY_DN;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;
import static com.acmeinsurance.common.Constants.UID;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_ADOPTED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_CREATED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_DELETED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_MOVED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_RENAMED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UNCHANGED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UPDATED;
import static com.acmeinsurance.sync.core.SyncReport.SCOPE_ACCOUNTS;
import static com.acmeinsurance.sync.core.SyncReport.key;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.acmeinsurance.common.graph.GraphException;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.core.AccountLevel;
import com.acmeinsurance.sync.core.AccountNode;
import com.acmeinsurance.sync.core.AccountTreePlanner;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SafetyGuard;
import com.acmeinsurance.sync.core.SyncReport;
import com.acmeinsurance.sync.entra.EntraAccounts.Account;

/**
 * One Salesforce run against Entra, by the rules of the LDAP run: accounts Salesforce owns are created, moved,
 * renamed, updated and (within the safety limit) deleted; agents are written with their grants, and locked when
 * Salesforce no longer lists them.
 */
final class EntraSalesforceRun implements SyncTarget.SalesforceRun {

    /** Starts every message about one account record. */
    private static final String ACCOUNT = "account ";

    private final SyncConfig cfg;
    private final EntraAccounts accounts;
    private final EntraPeople agents;
    private final SyncReport r;
    /** Underwriting company name (lower case) to group ID; null when the sync does not manage them. */
    private Map<String, String> companies;
    /** Salesforce IDs of the records that have a place in this run's tree. */
    private Set<String> planned = Set.of();
    /** Salesforce IDs of every record Salesforce returned, placed or not. */
    private Set<String> seen = Set.of();

    EntraSalesforceRun(final SyncConfig cfg, final EntraAccounts accounts, final EntraPeople agents,
                       final SyncReport r) {
        this.cfg = cfg;
        this.accounts = accounts;
        this.agents = agents;
        this.r = r;
    }

    // ---- agencies, agreements, books ---------------------------------------

    @Override
    public void accounts(final AccountTreePlanner.Plan plan, final int sourceRows) {
        accounts.read();
        companies = cfg.accounts().underwritingCompanyField().isPresent() ? accounts.underwritingCompanies() : null;
        seen = plan.seenIds();
        planned = new HashSet<>();
        plan.ordered().forEach(p -> planned.add(p.node().sfId()));
        final Set<String> failed = new HashSet<>();
        for (final AccountTreePlanner.Planned p : plan.ordered()) { // parents come before their children
            if (!write(p.node(), failed)) {
                failed.add(p.node().sfId());
            }
        }
        removeAccounts(sourceRows);
    }

    /**
     * @param failed records not written so far; a record under one of them is skipped
     * @return false if the record was not written (its children are then skipped)
     */
    private boolean write(final AccountNode n, final Set<String> failed) {
        if (n.parentSfId() != null && failed.contains(n.parentSfId())) {
            r.error(ACCOUNT + n.sfId() + ": skipped because its parent could not be written");
            return false;
        }
        try {
            final String parentId = n.parentSfId() == null ? null : accounts.bySalesforceId(n.parentSfId()).id();
            final Account existing = accounts.bySalesforceId(n.sfId());
            return existing == null ? createOrAdopt(n, parentId) : update(n, parentId, existing);
        } catch (final GraphException | ApiException e) {
            r.error(ACCOUNT + n.sfId() + " (" + n.cn() + "): " + e.getMessage());
            return false;
        }
    }

    private boolean createOrAdopt(final AccountNode n, final String parentId) {
        final List<Account> there = accounts.at(n.level().label(), n.cn(), parentId, null);
        final Account byHand = there.stream().filter(a -> a.value(ACME_SALESFORCE_ID) == null).findFirst()
                .orElse(null);
        if (byHand != null) {
            return adopt(n, byHand);
        }
        if (taken(n, there)) {
            return false;
        }
        final Map<String, List<String>> values = new LinkedHashMap<>();
        values.put(ACME_SALESFORCE_ID, List.of(n.sfId()));
        values.put(ACME_SOURCE, List.of(SOURCE_SALESFORCE));
        final List<String> company = company(n, null);
        if (company != null) {
            values.put(ACME_UNDERWRITING_COMPANY_DN, company);
        }
        accounts.create(n.level().label(), n.cn(), parentId, n.displayName(), values);
        count(COUNT_CREATED);
        return true;
    }

    /**
     * Whether another record keeps this number under this parent. One that this run moves, renames or deletes does
     * not count: Entra allows the two to share it until then.
     */
    private boolean taken(final AccountNode n, final List<Account> there) {
        for (final Account a : there) {
            final String otherId = a.value(ACME_SALESFORCE_ID);
            if (otherId == null) {
                r.error(ACCOUNT + n.sfId() + ": " + a.label() + " was created by hand and has the number '" + n.cn()
                        + "'");
                return true;
            }
            if (!planned.contains(otherId) && seen.contains(otherId)) {
                r.error(ACCOUNT + n.sfId() + ": " + a.label() + " already holds Salesforce record " + otherId
                        + " (two records share cn '" + n.cn() + "' under the same parent?)");
                return true;
            }
        }
        return false;
    }

    private boolean adopt(final AccountNode n, final Account a) {
        if (!cfg.safety().adoptUnowned()) {
            r.error(ACCOUNT + n.sfId() + ": " + a.label() + " was created by hand; set "
                    + "sync.safety.adopt-unowned=true to let the sync take it over");
            return false;
        }
        final Map<String, List<String>> changes = new LinkedHashMap<>();
        changes.put(ACME_SALESFORCE_ID, List.of(n.sfId()));
        changes.put(ACME_SOURCE, List.of(SOURCE_SALESFORCE));
        if (n.displayName() != null) {
            changes.put(DISPLAY_NAME, List.of(n.displayName()));
        }
        final List<String> company = company(n, a.value(ACME_UNDERWRITING_COMPANY_DN));
        if (company != null) {
            changes.put(ACME_UNDERWRITING_COMPANY_DN, company);
        }
        accounts.change(a, changes);
        count(COUNT_ADOPTED);
        return true;
    }

    /** Moves or renames an account the sync owns to where the plan puts it, then brings its attributes up to date. */
    private boolean update(final AccountNode n, final String parentId, final Account a) {
        final String owner = a.value(ACME_SOURCE);
        if (!SOURCE_SALESFORCE.equalsIgnoreCase(owner)) {
            r.error(ACCOUNT + n.sfId() + ": " + a.label() + " is owned by '" + owner + "', not the Salesforce sync");
            return false;
        }
        if (!a.level().equals(n.level().label())) {
            r.error(ACCOUNT + n.sfId() + ": record type changed to " + n.level().label() + "; delete " + a.label()
                    + " and the next run recreates it");
            return false;
        }
        final boolean renamed = !n.cn().equals(a.value(CN));
        final boolean placed = EntraAccounts.isUnder(a, parentId);
        if ((renamed || !placed) && taken(n, accounts.at(a.level(), n.cn(), parentId, a.id()))) {
            return false;
        }
        final boolean moved = !placed && accounts.move(a, parentId);
        final Map<String, List<String>> changes = new LinkedHashMap<>();
        if (renamed) {
            accounts.change(a, Map.of(CN, List.of(n.cn())));
        }
        if (moved || renamed) {
            count(moved ? COUNT_MOVED : COUNT_RENAMED);
        }
        // Entra wants a display name: the number stands in when Salesforce has none.
        final String name = n.displayName() == null ? n.cn() : n.displayName();
        if (!name.equals(a.value(DISPLAY_NAME))) {
            changes.put(DISPLAY_NAME, List.of(name));
        }
        final List<String> company = company(n, a.value(ACME_UNDERWRITING_COMPANY_DN));
        if (company != null) {
            changes.put(ACME_UNDERWRITING_COMPANY_DN, company);
        }
        if (!changes.isEmpty()) {
            accounts.change(a, changes);
        }
        count(changes.isEmpty() ? COUNT_UNCHANGED : COUNT_UPDATED);
        return true;
    }

    /**
     * The value that gives an agreement the underwriting company Salesforce names; an empty list removes it.
     *
     * @return null when nothing changes: not an agreement, not managed, already right, or a company that is not in
     *         the directory (reported as an error; the current value stays)
     */
    private List<String> company(final AccountNode n, final String have) {
        if (companies == null || n.level() != AccountLevel.AGREEMENT) {
            return null;
        }
        if (n.underwritingCompany() == null) {
            return have == null ? null : List.of();
        }
        final String want = companies.get(n.underwritingCompany().toLowerCase(Locale.ROOT));
        if (want == null) {
            r.error("agreement " + n.sfId() + " (" + n.cn() + "): underwriting company '" + n.underwritingCompany()
                    + "' is not in the directory");
            return null;
        }
        return want.equals(have) ? null : List.of(want);
    }

    /** Deletes owned accounts whose Salesforce record is gone, children first; their grants go with them. */
    private void removeAccounts(final int sourceRows) {
        final List<Account> owned = accounts.all().stream().filter(a -> a.value(ACME_SALESFORCE_ID) != null
                && SOURCE_SALESFORCE.equalsIgnoreCase(a.value(ACME_SOURCE))).toList();
        final List<Account> gone = EntraAccounts.deepestFirst(owned.stream()
                .filter(a -> !seen.contains(a.value(ACME_SALESFORCE_ID))).toList());
        final var refusal = SafetyGuard.checkRemoval(sourceRows, owned.size(), gone.size(),
                cfg.safety().maxRemovePercent());
        if (refusal.isPresent()) {
            r.error("accounts not removed: " + refusal.get());
            return;
        }
        for (final Account a : gone) {
            if (a.hasChildren()) {
                r.error(ACCOUNT + a.label() + " is gone from Salesforce but was not deleted: it still has accounts "
                        + "below it");
                continue;
            }
            try {
                accounts.delete(a);
                count(COUNT_DELETED);
            } catch (final GraphException e) {
                r.error(ACCOUNT + a.label() + " is gone from Salesforce but was not deleted: " + e.getMessage());
            }
        }
    }

    private void count(final String outcome) {
        r.inc(key(SCOPE_ACCOUNTS, outcome));
    }

    // ---- brokers and agents ------------------------------------------------

    @Override
    public Map<String, String> accountIndex() {
        final Map<String, String> ids = new HashMap<>();
        for (final Account a : accounts.all()) {
            if (a.value(ACME_SALESFORCE_ID) != null) {
                ids.put(a.value(ACME_SALESFORCE_ID), a.id());
            }
        }
        return ids;
    }

    @Override
    public void agents(final List<PersonSpec> people, final int sourceRows) {
        agents.readAll();
        final Set<String> listed = new HashSet<>();
        for (final PersonSpec spec : people) {
            listed.add(spec.sfId());
            try {
                agents.upsert(spec);
            } catch (final GraphException | ApiException e) {
                r.error("agent " + spec.uid() + " (" + spec.sfId() + "): " + e.getMessage());
            }
        }
        // Agents who are no longer returned (deactivated or filtered out in Salesforce) are locked, not deleted.
        final List<EntraPeople.Person> owned = agents.ownedFromSalesforce();
        final List<EntraPeople.Person> gone = owned.stream().filter(x -> x.value(ACME_DEACTIVATED) == null
                && !listed.contains(x.value(ACME_SALESFORCE_ID))).toList();
        final var refusal = SafetyGuard.checkRemoval(sourceRows, owned.size(), gone.size(),
                cfg.safety().maxRemovePercent());
        if (refusal.isPresent()) {
            r.error("agents not deactivated: " + refusal.get());
            return;
        }
        for (final EntraPeople.Person x : gone) {
            try {
                agents.deactivate(x);
            } catch (final GraphException e) {
                r.error("agent " + x.value(UID) + ": " + e.getMessage());
            }
        }
    }
}
