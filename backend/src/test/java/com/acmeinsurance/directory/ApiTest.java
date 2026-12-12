package com.acmeinsurance.directory;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.auth.SessionStore;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;

/** The InsureDirectory HTTP surface for a browser that has not signed in. */
@QuarkusTest
class ApiTest {

    @Inject
    SessionStore sessions;

    @Test
    void theApiNeedsASession() {
        given().when().get("/api/me").then().statusCode(401)
                .header("Content-Security-Policy", containsString("frame-ancestors 'none'"))
                .body("error", equalTo("sign_in_required"));
        given().header("Cookie", "idir_session=made-up").when().get("/api/kinds").then().statusCode(401);
    }

    @Test
    void changesNeedTheRequestedWithHeader() {
        given().contentType("application/json").body("{}").when().post("/api/query/run").then().statusCode(403)
                .body("error", equalTo("csrf"));
    }

    @Test
    void loginRedirectsToTheTokenServiceOnTheSameOriginWithPkce() {
        given().redirects().follow(false).queryParam("returnTo", "/people/member").when().get("/auth/login")
                .then().statusCode(302)
                .header("Location", startsWith("/oauth2/authorize?response_type=code"))
                .header("Location", containsString("client_id=insure-directory"))
                .header("Location", containsString("code_challenge_method=S256"))
                .header("Location", containsString("redirect_uri=http%3A%2F%2Flocalhost%3A8080%2Fauth%2Fcallback"));
    }

    @Test
    void aCallbackWithoutAPendingSignInEndsOnTheSignedOutPage() {
        given().redirects().follow(false).queryParam("code", "x").queryParam("state", "unknown").when()
                .get("/auth/callback").then().statusCode(302).header("Location", equalTo("/signed-out?reason=expired"));
    }

    @Test
    void theSyncAndMigrationPagesNeedASession() {
        given().when().get("/api/sync/salesforce").then().statusCode(401).body("error", equalTo("sign_in_required"));
        given().when().post("/api/sync/salesforce").then().statusCode(403).body("error", equalTo("csrf"));
        given().when().get("/api/migration/report").then().statusCode(401).body("error", equalTo("sign_in_required"));
    }

    /** A signed-in browser's cookie, without going through the sign-in page. */
    private String cookie(final String... permissions) {
        final Session s = sessions.create(Instant.now());
        s.update("csr.one", "Casey Rep", Set.of(permissions), "token", Instant.now().plusSeconds(3600), null);
        return "idir_session=" + s.id();
    }

    @Test
    void theSyncPageNeedsRunSync() {
        given().header("Cookie", cookie("view-entries", "edit-entries")).when().get("/api/sync/salesforce")
                .then().statusCode(403);
        final String runner = cookie("view-entries", "run-sync");
        given().header("Cookie", runner).when().get("/api/sync/salesforce").then().statusCode(200)
                .body("enabled", equalTo(false)).body("running", equalTo(false)).body("last", nullValue());
        given().header("Cookie", runner).header("X-Requested-With", "InsureDirectory").when()
                .post("/api/sync/salesforce").then().statusCode(409).body("error", equalTo("sync_disabled"));
    }

    @Test
    void theMigrationReportReadsOpenLdapWithoutATenant() {
        given().header("Cookie", cookie("view-entries")).when().get("/api/migration/report").then().statusCode(403);
        given().header("Cookie", cookie("view-entries", "edit-entries")).when().get("/api/migration/report").then()
                .statusCode(200).body("entraChecked", equalTo(false)).body("people.uid", hasItem("sample.agent"));
    }

    @Test
    void requestHeadersAreNotEchoed() {
        given().header("Cookie", "idir_session=secret-value").when().get("/api/me").then()
                .header("Cookie", org.hamcrest.Matchers.nullValue());
    }

    @Test
    void theOpenApiDocumentListsTheOperations() {
        given().when().get("/openapi").then().statusCode(200)
                .body(containsString("/api/entries/{kind}/{id}/password-reset"));
    }
}
