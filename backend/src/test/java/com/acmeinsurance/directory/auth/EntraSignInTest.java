package com.acmeinsurance.directory.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jose4j.jwt.MalformedClaimException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraTokens;
import com.acmeinsurance.common.testsupport.FakeGraph;
import com.acmeinsurance.common.testsupport.TestEntraConfig;
import com.acmeinsurance.common.web.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;

/** InsureDirectory signing staff in through Entra ID (DIRECTORY=entra), against a fake Entra. */
class EntraSignInTest {

    private static final String REDIRECT = "http://localhost:8080/auth/callback";
    private FakeGraph fake;
    private EntraSignIn signIn;

    @BeforeEach
    void setUp() {
        fake = new FakeGraph();
        final EntraConfig cfg = new TestEntraConfig(fake);
        signIn = new EntraSignIn(cfg, new EntraTokens(cfg, new ObjectMapper()));
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    @Test
    void sendsTheBrowserToEntraWithPkceAndTheApiScope() {
        final URI u = URI.create(signIn.authorizeUrl("st1", "ch1", REDIRECT));
        assertEquals(fake.base() + "/" + FakeGraph.TENANT + "/oauth2/v2.0/authorize", u.getScheme() + "://"
                + u.getAuthority() + u.getPath());
        final String q = u.getQuery();
        assertTrue(q.contains("client_id=" + FakeGraph.SIGN_IN_CLIENT_ID), q);
        assertTrue(q.contains("scope=openid+offline_access+api://" + FakeGraph.API_APP_ID + "/access"), q);
        assertTrue(q.contains("code_challenge=ch1") && q.contains("code_challenge_method=S256"), q);
        assertTrue(q.contains("state=st1") && q.contains("redirect_uri=" + REDIRECT), q);
    }

    @Test
    void signsOutOfEntraAndComesBackToTheRegisteredAddress() {
        final URI u = URI.create(signIn.signOutUrl(REDIRECT));
        assertEquals("/" + FakeGraph.TENANT + "/oauth2/v2.0/logout", u.getPath());
        assertEquals("post_logout_redirect_uri=" + REDIRECT, u.getQuery());
    }

    @Test
    void redeemsTheCodeAndReadsTheDirectoryRolesAndUid() throws MalformedClaimException {
        final String code = fake.issueCode(Map.of("uid", "csr1", "name", "CSR One", "roles",
                List.of("directory.view-entries", "directory.edit-entries", "tester")));
        final OAuthClient.Tokens t = signIn.redeemCode(code, "verifier", REDIRECT);
        assertEquals(fake.issuer(), t.claims().getIssuer());
        assertEquals(Set.of("view-entries", "edit-entries"), AuthFlow.permissions(t.claims()));
        assertEquals("csr1", t.claims().getClaimValue("uid"));
        // The refresh token gives a new, verified access token.
        final OAuthClient.Tokens again = signIn.refresh(t.refreshToken());
        assertEquals(Set.of("view-entries", "edit-entries"), AuthFlow.permissions(again.claims()));
        assertEquals(401, assertThrows(ApiException.class, () -> signIn.redeemCode(code, "verifier", REDIRECT))
                .status());
    }

    @Test
    void refusesATokenForAnotherAudience() {
        final String code = fake.issueCode(Map.of("aud", "some-other-api", "roles", List.of("directory.view-entries")));
        assertEquals(401, assertThrows(ApiException.class, () -> signIn.redeemCode(code, "v", REDIRECT)).status());
    }
}
