package com.acmeinsurance.sync.salesforce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.acmeinsurance.common.testsupport.EntraSyncFixture;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.directory.db.Database;
import com.acmeinsurance.directory.service.SyncRuns;
import com.acmeinsurance.directory.testsupport.TestConfig;
import com.acmeinsurance.sync.SyncConfig;

/** Starting the Salesforce sync from InsureDirectory: in the background, one at a time, and in the audit log. */
class SyncRunsTest {

    @TempDir
    private Path tmp;
    private EntraSyncFixture entra;
    private AuditLog audit;
    /** Salesforce answers once this is opened. */
    private final CountDownLatch salesforce = new CountDownLatch(1);
    /** The thread the run is on, known once it asks Salesforce for something. */
    private final CompletableFuture<Thread> worker = new CompletableFuture<>();

    @BeforeEach
    void setUp() {
        entra = new EntraSyncFixture();
        audit = new AuditLog(new Database(new TestConfig(tmp.resolve("test.db").toString(), false)));
    }

    @AfterEach
    void tearDown() {
        salesforce.countDown();
        entra.close();
    }

    private SyncRuns runs(final String enabled) {
        final SyncConfig cfg = EntraSyncFixture.config(Map.of("sync.salesforce.enabled", enabled,
                "sync.accounts.record-types.Agency", "agency"));
        final SalesforceReader slow = soql -> {
            worker.complete(Thread.currentThread());
            try {
                assertTrue(salesforce.await(10, TimeUnit.SECONDS));
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return List.of();
        };
        return new SyncRuns(cfg, new SalesforceSyncService(cfg, slow, entra.target(cfg)), audit);
    }

    private int audited() throws Exception {
        return audit.recent(null, null, "run-sync", null, null, null).size();
    }

    @Test
    void startsInTheBackgroundAndOnlyOnce() throws Exception {
        final SyncRuns runs = runs("true");
        assertFalse(runs.status().running());
        assertNull(runs.status().last());

        assertTrue(runs.start(null).running());
        assertTrue(runs.start(null).running());
        assertEquals(1, audited());

        salesforce.countDown();
        assertTrue(worker.get(10, TimeUnit.SECONDS).join(Duration.ofSeconds(10)));
        assertFalse(runs.status().running());
        assertEquals("salesforce", runs.status().last().get("sync"));
    }

    @Test
    void refusesWhenTheSyncIsTurnedOff() throws Exception {
        final SyncRuns runs = runs("false");
        assertFalse(runs.status().enabled());
        final ApiException e = assertThrows(ApiException.class, () -> runs.start(null));
        assertEquals(409, e.status());
        assertEquals(0, audited());
    }
}
