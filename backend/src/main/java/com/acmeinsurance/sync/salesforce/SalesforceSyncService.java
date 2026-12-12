package com.acmeinsurance.sync.salesforce;

import static com.acmeinsurance.common.Constants.JSON_STATUS;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_SKIPPED_OTHER_TYPES;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_SOURCE_ROWS;
import static com.acmeinsurance.sync.core.SyncReport.SCOPE_ACCOUNTS;
import static com.acmeinsurance.sync.core.SyncReport.SCOPE_AGENTS;
import static com.acmeinsurance.sync.core.SyncReport.key;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.jboss.logging.Logger;

import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.core.AccountLevel;
import com.acmeinsurance.sync.core.AccountMapper;
import com.acmeinsurance.sync.core.AccountTreePlanner;
import com.acmeinsurance.sync.core.AgentMapper;
import com.acmeinsurance.sync.core.SyncReport;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;

/**
 * Mirrors Salesforce into the directory DIRECTORY picks ({@link SyncTarget}):
 * <ol>
 * <li>agency/agreement/book Account records become the account tree;</li>
 * <li>User records (brokers and agents) become agents, with grants of accounts in that tree.</li>
 * </ol>
 * Every run is a full, idempotent comparison, so it is safe to run as often as
 * needed; change events from Salesforce just trigger an earlier run.
 *
 * <p>Internal users, members and others are not in Salesforce and are never
 * touched here (see CsvIntakeService).
 */
@ApplicationScoped
@Named("salesforceSync")
public class SalesforceSyncService {

    private static final Logger LOG = Logger.getLogger(SalesforceSyncService.class);

    private final SyncConfig cfg;
    private final SalesforceReader salesforce;
    private final SyncTarget target;

    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final AtomicReference<Map<String, Object>> last = new AtomicReference<>(Map.of(JSON_STATUS, "no run yet"));

    public SalesforceSyncService(final SyncConfig cfg, final SalesforceReader salesforce,
                                 final SyncTarget target) {
        this.cfg = cfg;
        this.salesforce = salesforce;
        this.target = target;
    }

    /** Full comparison of Salesforce against the directory. Skips if a run is in progress. */
    public Map<String, Object> fullSync() {
        if (!running.compareAndSet(false, true)) {
            return Map.of(JSON_STATUS, "skipped: a sync is already running");
        }
        return run();
    }

    /**
     * Starts a run and returns at once; {@link #isRunning} and {@link #lastReport} tell how it goes.
     *
     * @return false if one is in progress already
     */
    public boolean start() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofVirtual().name("salesforce-sync").start(this::run);
        return true;
    }

    public boolean isRunning() {
        return running.get();
    }

    /** One run; the caller has set running, and this clears it. */
    private Map<String, Object> run() {
        try {
            final Map<String, Object> result = compare();
            last.set(result);
            return result;
        } finally {
            running.set(false);
        }
    }

    private Map<String, Object> compare() {
        final SyncReport r = new SyncReport(SOURCE_SALESFORCE);
        try {
            dirty.set(false);
            final SyncTarget.SalesforceRun run = target.salesforceRun(r);
            syncAccounts(run, r);
            if (cfg.agents().enabled()) {
                syncAgents(run, r);
            }
        } catch (final IOException | RuntimeException e) {
            LOG.error("Salesforce sync failed", e);
            r.error("sync aborted: " + e.getMessage());
        }
        r.finish();
        LOG.info(r);
        return r.toMap();
    }

    /** Called for each Salesforce change event; the next debounce tick runs a sync. */
    public void markDirty() {
        dirty.set(true);
    }

    /** Runs a sync if a change event arrived since the last one; otherwise returns null. */
    public Map<String, Object> runIfDirty() {
        return dirty.get() ? fullSync() : null;
    }

    /** Whether a run has finished since the app started: lastReport is then a report. */
    public boolean hasRun() {
        return !last.get().containsKey(JSON_STATUS);
    }

    public Map<String, Object> lastReport() {
        return last.get();
    }

    private void syncAccounts(final SyncTarget.SalesforceRun run, final SyncReport r) throws IOException {
        final SyncConfig.Accounts a = cfg.accounts();
        final Map<String, AccountLevel> types = new LinkedHashMap<>();
        a.recordTypes().forEach((sfType, level) -> types.put(sfType, AccountLevel.parse(level)));
        final var mapping = new AccountMapper.Mapping(a.idField(), a.parentField(), a.levelField(), a.cnField(),
                a.nameField(), types, a.underwritingCompanyField().orElse(null));

        final List<Map<String, Object>> rows = salesforce.query(a.soql());
        r.set(key(SCOPE_ACCOUNTS, COUNT_SOURCE_ROWS), rows.size());
        final AccountMapper.Result mapped = AccountMapper.map(rows, mapping);
        mapped.warnings().forEach(r::warn);
        r.set(key(SCOPE_ACCOUNTS, COUNT_SKIPPED_OTHER_TYPES), mapped.skipped());

        final AccountTreePlanner.Plan plan = AccountTreePlanner.plan(mapped.nodes(), cfg.ldap().agenciesDn());
        plan.rejected().forEach(x -> r.error("account " + x.node().sfId() + " (" + x.node().cn() + "): "
                + x.reason()));
        run.accounts(plan, rows.size());
    }

    private void syncAgents(final SyncTarget.SalesforceRun run, final SyncReport r) throws IOException {
        final SyncConfig.Agents ag = cfg.agents();
        final Map<String, String> accounts = run.accountIndex();
        final List<Map<String, Object>> users = salesforce.query(ag.soql());
        r.set(key(SCOPE_AGENTS, COUNT_SOURCE_ROWS), users.size());
        Map<String, Set<String>> entitlements = Map.of();
        if (ag.entitlementSoql().isPresent()) {
            entitlements = AgentMapper.indexEntitlements(salesforce.query(ag.entitlementSoql().get()),
                    ag.entitlementContactField(), ag.entitlementAccountField());
        }
        final var mapping = new AgentMapper.Mapping(ag.idField(), ag.uidField(), ag.activeField(), ag.contactField(),
                ag.agencyField().orElse(null), ag.attributes());
        final AgentMapper.Result mapped = AgentMapper.map(users, entitlements, mapping, accounts::get);
        mapped.warnings().forEach(r::warn);
        run.agents(mapped.people(), users.size());
    }
}
