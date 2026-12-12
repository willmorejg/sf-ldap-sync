package com.acmeinsurance.directory.service;

import static com.acmeinsurance.common.Constants.PROPERTY_SESSION;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;

import java.util.Map;

import org.apache.camel.ExchangeProperty;

import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.salesforce.SalesforceSyncService;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;

/**
 * The Salesforce sync for the signed-in user. /sync/salesforce wants an access token, and a browser never sees one
 * here. A run can take minutes, so it is started and the page asks how it goes.
 */
@ApplicationScoped
@Named("syncRuns")
public class SyncRuns {

    static final String ACTION_RUN_SYNC = "run-sync";
    /** What the audit log shows as the entry. */
    private static final String AUDIT_ENTRY = "Salesforce sync";
    private static final String SYNC_DISABLED = "sync_disabled";

    /** @param last the report of the last run since the backend started, or null */
    public record Status(boolean enabled, boolean dryRun, boolean running, Map<String, Object> last) {
    }

    private final SyncConfig cfg;
    private final SalesforceSyncService sync;
    private final AuditLog audit;

    public SyncRuns(final SyncConfig cfg, final SalesforceSyncService sync, final AuditLog audit) {
        this.cfg = cfg;
        this.sync = sync;
        this.audit = audit;
    }

    /** GET /api/sync/salesforce */
    public Status status() {
        // running is read first: a run that ends in between is then still "running" here, never without its report.
        final boolean running = sync.isRunning();
        return new Status(cfg.salesforce().enabled(), cfg.safety().dryRun(), running,
                sync.hasRun() ? sync.lastReport() : null);
    }

    /** POST /api/sync/salesforce: nothing more happens when a run, scheduled or not, is in progress. */
    public Status start(@ExchangeProperty(PROPERTY_SESSION) final Session session) {
        if (!cfg.salesforce().enabled()) {
            throw new ApiException(409, SYNC_DISABLED, "The Salesforce sync is turned off (SF_ENABLED=false)");
        }
        if (sync.start()) {
            audit.log(EntryRules.actor(session), ACTION_RUN_SYNC, SOURCE_SALESFORCE, AUDIT_ENTRY, null);
        }
        return status();
    }
}
