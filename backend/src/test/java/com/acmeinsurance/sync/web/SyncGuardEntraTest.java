package com.acmeinsurance.sync.web;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraTokens;
import com.acmeinsurance.common.testsupport.FakeGraph;
import com.acmeinsurance.common.testsupport.TestEntraConfig;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.DirectoryConfig;
import com.acmeinsurance.directory.auth.EntraSignIn;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;

/** The sync trigger with DIRECTORY=entra: Entra's access tokens for acme-insurance-api, with the sync.run-sync role. */
class SyncGuardEntraTest {

    private FakeGraph fake;
    private EntraSignIn signIn;
    private SyncGuard guard;

    @BeforeEach
    void setUp() {
        fake = new FakeGraph();
        final EntraConfig entra = new TestEntraConfig(fake);
        final EntraTokens tokens = new EntraTokens(entra, new ObjectMapper());
        signIn = new EntraSignIn(entra, tokens);
        final DirectoryConfig cfg = new SmallRyeConfigBuilder().withMapping(DirectoryConfig.class)
                .withSources(new PropertiesConfigSource(Map.of("directory.backend", "entra", "directory.public-url",
                        "http://localhost", "directory.db.path", "x"), "test", 500))
                .build().getConfigMapping(DirectoryConfig.class);
        guard = new SyncGuard(null, tokens, cfg);
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    private String bearer(final Map<String, Object> claims) {
        return "Bearer " + signIn.redeemCode(fake.issueCode(claims), "v", "http://localhost/cb").accessToken();
    }

    @Test
    void theRunSyncRoleIsEnough() {
        final String token = bearer(Map.of("roles", List.of("sync.run-sync")));
        assertDoesNotThrow(() -> guard.check(token));
    }

    @Test
    void otherRolesAreRefused() {
        final String token = bearer(Map.of("roles", List.of("directory.edit-entries", "tester")));
        final ApiException e = assertThrows(ApiException.class, () -> guard.check(token));
        assertEquals(403, e.status());
        assertTrue(e.challenge().contains("insufficient_scope"), e.challenge());
    }

    @Test
    void anythingButAnEntraTokenIs401() {
        final ApiException e = assertThrows(ApiException.class, () -> guard.check("Bearer not-a-jwt"));
        assertEquals(401, e.status());
        assertEquals("invalid_token", e.error());
        assertEquals(401, assertThrows(ApiException.class, () -> guard.check(null)).status());
    }
}
