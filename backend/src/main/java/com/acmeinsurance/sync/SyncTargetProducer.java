package com.acmeinsurance.sync;

import com.acmeinsurance.directory.DirectoryConfig;
import com.acmeinsurance.sync.entra.EntraSyncTarget;
import com.acmeinsurance.sync.ldap.LdapSyncTarget;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** Picks the sync's target by DIRECTORY, as InsureDirectory picks its store. Only the chosen one is created. */
@ApplicationScoped
public class SyncTargetProducer {

    @Produces
    // @Singleton, not @ApplicationScoped: the target chosen at startup never changes, so a client proxy would add
    // nothing.
    @Singleton
    SyncTarget target(final DirectoryConfig cfg, final Instance<LdapSyncTarget> ldap,
                      final Instance<EntraSyncTarget> entra) {
        return cfg.backend() == DirectoryConfig.Backend.ENTRA ? entra.get() : ldap.get();
    }
}
