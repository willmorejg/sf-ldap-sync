package com.acmeinsurance.common.log;

import static com.acmeinsurance.common.testsupport.TestDirectory.AGENTS;
import static com.acmeinsurance.common.testsupport.TestDirectory.DEMO_APP_SECRET;
import static com.acmeinsurance.common.testsupport.TestDirectory.FEATURES;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.jboss.logmanager.ExtLogRecord;
import org.jboss.logmanager.formatters.PatternFormatter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.acmeinsurance.common.testsupport.LdapTestResource;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;

/** The request log against the real app: Quarkus REST (/oauth2) and Camel REST (/sync, /api). */
@QuarkusTest
class HttpLogTest {

    private static final String PASSWORD = "Log-test-Passw0rd!";
    private static final String RUN_SYNC = "cn=run-sync,cn=sync," + FEATURES;
    private static final String UID = "log.runner";
    /** The message alone, formatted as the console handler formats it. */
    private static final PatternFormatter MESSAGE = new PatternFormatter("%s");

    @TestHTTPResource("/")
    URI base;

    /** Every record logged while a test runs, from any logger. */
    private final List<ExtLogRecord> records = new CopyOnWriteArrayList<>();
    /** Released once per record, so a test can wait for the next one. */
    private final Semaphore published = new Semaphore(0);
    private final Handler capture = new Handler() {
        @Override
        public void publish(final LogRecord r) {
            final ExtLogRecord e = (ExtLogRecord) r;
            e.copyMdc();
            records.add(e);
            published.release();
        }

        @Override
        public void flush() {
            // nothing buffered
        }

        @Override
        public void close() {
            // nothing to release
        }
    };

    @BeforeAll
    static void user() throws Exception {
        if (LdapTestResource.directory().server().getEntry("uid=" + UID + "," + AGENTS) == null) {
            LdapTestResource.directory().add("dn: uid=" + UID + "," + AGENTS, "objectClass: inetOrgPerson",
                    "objectClass: acmeUser", "objectClass: acmeAccountAccess", "objectClass: acmeFeatureAccess",
                    "uid: " + UID, "cn: " + UID, "sn: " + UID, "acmeUserType: agent", "userPassword: " + PASSWORD,
                    "acmeFeatureDN: " + RUN_SYNC);
        }
    }

    @BeforeEach
    void attach() {
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void detach() {
        Logger.getLogger("").removeHandler(capture);
    }

    /**
     * The request log's lines for one trace ID. The response line is written once the response has gone out, so
     * the client can have it first: wait a little for both lines.
     */
    private List<ExtLogRecord> http(final String traceId) throws InterruptedException {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<ExtLogRecord> lines;
        do {
            lines = records.stream().filter(r -> HttpLog.class.getName().equals(r.getLoggerName()))
                    .filter(r -> traceId.equals(r.getMdc("traceId"))).toList();
            if (lines.size() >= 2) {
                break;
            }
            published.tryAcquire(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS);
        } while (System.nanoTime() < until);
        return lines;
    }

    private static String line(final ExtLogRecord r) {
        return MESSAGE.format(r);
    }

    private static Response passwordGrant(final String password) {
        return given().auth().preemptive().basic("demo-app", DEMO_APP_SECRET)
                .header("X-Forwarded-For", "203.0.113.7, 10.0.0.2")
                .formParam("grant_type", "password").formParam("username", UID).formParam("password", password)
                .post("/oauth2/token");
    }

    @Test
    void aTokenRequestIsLoggedWithSecretsMasked() throws InterruptedException {
        final Response r = passwordGrant(PASSWORD);
        r.then().statusCode(200);
        final String traceId = r.header("X-Trace-Id");
        assertNotNull(traceId);
        final String accessToken = r.path("access_token");

        final List<ExtLogRecord> lines = http(traceId);
        assertEquals(2, lines.size(), lines.stream().map(HttpLogTest::line).toList().toString());
        final String request = line(lines.get(0));
        final String response = line(lines.get(1));
        assertTrue(request.startsWith("--> POST /oauth2/token client=203.0.113.7 (via 127.0.0.1)"), request);
        assertTrue(request.contains("grant_type=password"), request);
        assertTrue(request.contains("password=****"), request);
        assertFalse(request.contains(PASSWORD), request);
        assertTrue(response.startsWith("<-- 200 POST /oauth2/token "), response);
        assertTrue(response.contains("\"access_token\":\"****\""), response);
        assertFalse(response.contains(accessToken), response);
        assertEquals("203.0.113.7", lines.get(0).getMdc("clientIp"));
        assertEquals("200", lines.get(1).getMdc("httpStatus"));

        // The token service's own line, on its worker thread, carries the same trace ID.
        assertTrue(records.stream().anyMatch(x -> traceId.equals(x.getMdc("traceId"))
                && line(x).startsWith("password grant: " + UID)), "no MDC on the app's line");
    }

    /**
     * HTTP/2 (h2c), as Java's HttpClient speaks it to the token service (insure-ldap-sample does): the body must
     * still reach Quarkus REST and Camel, and still be logged. Quarkus REST pauses every request it takes, which an
     * HTTP/2 request refuses once its body has been read, so nothing may read the body ahead of it.
     */
    @Test
    void http2RequestsAreAnsweredAndLogged() throws Exception {
        final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        // The upgrade to h2c happens on a request without a body; the POSTs then go over HTTP/2.
        final HttpResponse<String> first = client.send(HttpRequest.newBuilder(base.resolve(
                "/.well-known/oauth-authorization-server")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(HttpClient.Version.HTTP_2, first.version());
        final String basic = "Basic " + Base64.getEncoder()
                .encodeToString(("demo-app:" + DEMO_APP_SECRET).getBytes(StandardCharsets.UTF_8));
        final HttpResponse<String> token = client.send(HttpRequest.newBuilder(base.resolve("/oauth2/token"))
                .header("Authorization", basic).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=password&username=" + UID + "&password="
                        + PASSWORD)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(HttpClient.Version.HTTP_2, token.version());
        assertEquals(200, token.statusCode(), token.body());
        final List<ExtLogRecord> lines = http(token.headers().firstValue("X-Trace-Id").orElseThrow());
        assertEquals("--> POST /oauth2/token client=127.0.0.1 body=grant_type=password&username=" + UID
                + "&password=****", line(lines.get(0)));
        assertTrue(line(lines.get(1)).contains("\"access_token\":\"****\""), line(lines.get(1)));

        final HttpResponse<String> sync = client.send(HttpRequest.newBuilder(base.resolve("/sync/salesforce"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"client_secret\":\"s\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, sync.statusCode(), sync.body());
        final List<ExtLogRecord> syncLines = http(sync.headers().firstValue("X-Trace-Id").orElseThrow());
        assertEquals("--> POST /sync/salesforce client=127.0.0.1 body={\"client_secret\":\"****\"}",
                line(syncLines.get(0)));
    }

    @Test
    void anErrorCarriesItsMessage() throws InterruptedException {
        final Response r = passwordGrant("wrong-password");
        r.then().statusCode(400);
        final List<ExtLogRecord> lines = http(r.header("X-Trace-Id"));
        final String response = line(lines.get(1));
        assertTrue(response.startsWith("<-- 400 POST /oauth2/token"), response);
        assertTrue(response.contains(" message="), response);
        assertFalse(line(lines.get(0)).contains("wrong-password"));
    }

    @Test
    void aCallersTraceparentIsKept() throws InterruptedException {
        final String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        given().header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .get("/.well-known/oauth-authorization-server")
                .then().header("X-Trace-Id", traceId);
        assertEquals(2, http(traceId).size());
        // A malformed one is replaced.
        final String other = given().header("traceparent", "00-xyz\r\nINJECTED-01").get("/oauth2/jwks")
                .then().statusCode(200).extract().header("X-Trace-Id");
        assertTrue(other.matches("[0-9a-f]{32}"), other);
    }

    @Test
    void camelRoutesAreLoggedWithTheirBodiesAndMdc() throws InterruptedException {
        final String token = passwordGrant(PASSWORD).path("access_token");
        records.clear();
        final Response r = given().header("Authorization", "Bearer " + token).contentType("application/json")
                .body("{\"note\":\"x\",\"client_secret\":\"s3cr3t\",\"nested\":{\"refreshToken\":\"abc\"}}")
                .post("/sync/salesforce?code=12345&dryRun=true");
        r.then().statusCode(503);
        final String traceId = r.header("X-Trace-Id");
        final List<ExtLogRecord> lines = http(traceId);
        assertEquals(2, lines.size(), records.stream().map(HttpLogTest::line).toList().toString());
        final String request = line(lines.get(0));
        assertTrue(request.startsWith("--> POST /sync/salesforce?code=****&dryRun=true client=127.0.0.1 body="),
                request);
        assertTrue(request.contains(
                "{\"note\":\"x\",\"client_secret\":\"****\",\"nested\":{\"refreshToken\":\"****\"}}"), request);
        final String response = line(lines.get(1));
        assertTrue(response.startsWith("<-- 503 POST /sync/salesforce?code=****&dryRun=true"), response);
        assertTrue(response.contains("body={"), response);
        assertTrue(response.contains("message="), response);
        assertTrue(records.stream().anyMatch(x -> traceId.equals(x.getMdc("traceId"))
                && line(x).startsWith("sync trigger by")), "no MDC on the Camel route's line");
    }

    @Test
    void aBinaryBodyIsOnlyDescribed() throws InterruptedException {
        final byte[] pdf = "%PDF-1.7 password=hunter2".getBytes(StandardCharsets.UTF_8);
        final Response r = given().contentType("application/pdf").body(pdf).post("/sync/salesforce");
        r.then().statusCode(401);
        final String request = line(http(r.header("X-Trace-Id")).get(0));
        assertTrue(request.endsWith("body=[binary application/pdf, " + pdf.length + " bytes]"), request);
    }

    @Test
    void theAngularAppAndQuarkusPathsAreNotLogged() {
        given().get("/q/openapi").then().header("X-Trace-Id", org.hamcrest.Matchers.nullValue());
        given().get("/people/agent");
        assertTrue(records.stream().noneMatch(r -> HttpLog.class.getName().equals(r.getLoggerName())),
                records.stream().map(HttpLogTest::line).toList().toString());
    }
}
