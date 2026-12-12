package com.acmeinsurance.sync.ldap;

import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.core.SyncReport;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Typed;
import jakarta.inject.Provider;

/** The sync writing to OpenLDAP, as svc-sync (DIRECTORY=ldap). */
@ApplicationScoped
@Typed(LdapSyncTarget.class)
public class LdapSyncTarget implements SyncTarget {

    private final SyncConfig cfg;
    private final Provider<LdapDirectory> directory;

    public LdapSyncTarget(final SyncConfig cfg, final Provider<LdapDirectory> directory) {
        this.cfg = cfg;
        this.directory = directory;
    }

    @Override
    public PeopleFeed csvFeed(final String userType, final SyncReport report) {
        return new LdapCsvFeed(cfg, directory.get(), userType, report);
    }

    @Override
    public SalesforceRun salesforceRun(final SyncReport report) {
        return new LdapSalesforceRun(cfg, directory.get(), report);
    }
}
