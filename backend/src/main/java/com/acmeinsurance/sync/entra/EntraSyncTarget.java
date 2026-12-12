package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.KIND_AGENCY;
import static com.acmeinsurance.common.Constants.KIND_AGREEMENT;
import static com.acmeinsurance.common.Constants.KIND_BOOK;
import static com.acmeinsurance.common.Constants.KIND_CLIENT;
import static com.acmeinsurance.common.Constants.SOURCE_CSV;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;
import static com.acmeinsurance.common.Constants.USER_TYPE_AGENT;

import java.util.Set;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.core.SyncReport;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Typed;

/**
 * The sync writing to Microsoft Entra ID through Graph (DIRECTORY=entra), as the acme-directory-backend app. People
 * are users and accounts security groups, as InsureDirectory keeps them (docs/entra.md).
 */
@ApplicationScoped
@Typed(EntraSyncTarget.class)
public class EntraSyncTarget implements SyncTarget {

    /** The kinds of account Salesforce keeps. */
    static final Set<String> SALESFORCE_LEVELS = Set.of(KIND_AGENCY, KIND_AGREEMENT, KIND_BOOK);
    /** Every kind of account a person can be granted. */
    static final Set<String> ACCOUNT_LEVELS = Set.of(KIND_AGENCY, KIND_AGREEMENT, KIND_BOOK, KIND_CLIENT);

    private final SyncConfig cfg;
    private final EntraObjects objects;
    private final EntraTenant tenant;
    private final EntraWrites writes;
    private final RecentGroups recentGroups = new RecentGroups();
    private final RecentPeople recentPeople = new RecentPeople();

    public EntraSyncTarget(final SyncConfig cfg, final GraphClient graph, final EntraObjects objects,
                           final EntraTenant tenant) {
        this.cfg = cfg;
        this.objects = objects;
        this.tenant = tenant;
        this.writes = new EntraWrites(graph, objects, cfg.safety().dryRun());
    }

    @Override
    public PeopleFeed csvFeed(final String userType, final SyncReport report) {
        final var profile = new EntraPeople.Profile(SOURCE_CSV, userType, ACCOUNT_LEVELS, true,
                cfg.safety().adoptUnowned());
        return new EntraCsvFeed(objects, tenant, new EntraPeople(objects, tenant, writes, profile,
                recentPeople, recentGroups, report));
    }

    @Override
    public SalesforceRun salesforceRun(final SyncReport report) {
        // Feature grants and client grants of agents are given by hand, never by the sync.
        final var profile = new EntraPeople.Profile(SOURCE_SALESFORCE, USER_TYPE_AGENT, SALESFORCE_LEVELS,
                cfg.agents().pruneGrants(), cfg.safety().adoptUnowned());
        return new EntraSalesforceRun(cfg, new EntraAccounts(objects, tenant, writes, recentGroups),
                new EntraPeople(objects, tenant, writes, profile, recentPeople, recentGroups, report),
                report);
    }
}
