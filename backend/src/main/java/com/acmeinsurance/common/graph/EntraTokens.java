package com.acmeinsurance.common.graph;

import static com.acmeinsurance.common.Constants.CLAIM_ROLES;
import static com.acmeinsurance.common.Constants.OIDC_AUTHORIZATION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_DISCOVERY;
import static com.acmeinsurance.common.Constants.OIDC_END_SESSION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_ISSUER;
import static com.acmeinsurance.common.Constants.OIDC_JWKS_URI;
import static com.acmeinsurance.common.Constants.OIDC_TOKEN_ENDPOINT;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.jboss.logging.Logger;
import org.jose4j.jwa.AlgorithmConstraints;
import org.jose4j.jwk.HttpsJwks;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.resolvers.HttpsJwksVerificationKeyResolver;

import com.acmeinsurance.common.web.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Entra as an OpenID Connect issuer: its endpoints, and the check every access token for acme-insurance-api gets
 * here, whether it comes from InsureDirectory's sign-in or with a request to the sync trigger.
 */
@ApplicationScoped
public class EntraTokens {

    /** Entra's endpoints, from its OpenID Connect discovery document. */
    public record Endpoints(String issuer, String authorize, String token, String jwks, String endSession) {
    }

    private static final Logger LOG = Logger.getLogger(EntraTokens.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int CLOCK_SKEW_SECONDS = 60;
    private static final String SIGN_IN_FAILED = "sign_in_failed";
    private static final String NOT_CONFIGURED = "not_configured";
    private static final String API_URI_PREFIX = "api://";
    /** App role values: feature.permission. */
    private static final String ROLE_SEPARATOR = ".";

    private final EntraConfig cfg;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final AtomicReference<Endpoints> endpoints = new AtomicReference<>();
    private final AtomicReference<JwtConsumer> consumer = new AtomicReference<>();

    public EntraTokens(final EntraConfig cfg, final ObjectMapper json) {
        this.cfg = cfg;
        this.json = json;
    }

    /** The permissions of one feature in a token's roles claim (directory.view-entries and so on). */
    public static Set<String> permissions(final JwtClaims claims, final String feature) {
        final Set<String> out = new TreeSet<>();
        if (claims.getClaimValue(CLAIM_ROLES) instanceof final List<?> roles) {
            final String prefix = feature + ROLE_SEPARATOR;
            roles.stream().map(String::valueOf).filter(r -> r.startsWith(prefix))
                    .forEach(r -> out.add(r.substring(prefix.length())));
        }
        return out;
    }

    /** Signature (RS256, a key Entra publishes), issuer, audience (acme-insurance-api) and expiry. */
    public JwtClaims verify(final String token) {
        if (token == null) {
            throw new ApiException(401, SIGN_IN_FAILED, "Entra returned no access token");
        }
        JwtConsumer c = consumer.get();
        if (c == null) {
            final Endpoints e = endpoints();
            c = new JwtConsumerBuilder()
                    .setVerificationKeyResolver(new HttpsJwksVerificationKeyResolver(new HttpsJwks(e.jwks())))
                    .setJwsAlgorithmConstraints(AlgorithmConstraints.ConstraintType.PERMIT,
                            AlgorithmIdentifiers.RSA_USING_SHA256)
                    .setExpectedIssuer(e.issuer())
                    .setExpectedAudience(apiAppId(), API_URI_PREFIX + apiAppId())
                    .setRequireExpirationTime()
                    .setRequireSubject()
                    .setAllowedClockSkewInSeconds(CLOCK_SKEW_SECONDS)
                    .build();
            consumer.set(c);
        }
        try {
            return c.processToClaims(token);
        } catch (final InvalidJwtException e) {
            LOG.infof("Entra access token refused: %s", e.getMessage());
            throw new ApiException(401, SIGN_IN_FAILED, "the access token from Entra did not verify");
        }
    }

    public Endpoints endpoints() {
        Endpoints e = endpoints.get();
        if (e == null) {
            final String authority = cfg.authority().filter(s -> !s.isBlank()).orElseThrow(() -> new ApiException(
                    503, NOT_CONFIGURED, "ENTRA_AUTHORITY is not set: run entra/setup.sh"));
            final HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(authority + OIDC_DISCOVERY))
                    .timeout(TIMEOUT).GET().build());
            final JsonNode d = read(r.body());
            if (r.statusCode() != 200 || !d.hasNonNull(OIDC_ISSUER)) {
                throw new ApiException(503, SIGN_IN_FAILED, "Entra's discovery document could not be read");
            }
            e = new Endpoints(d.path(OIDC_ISSUER).asText(), d.path(OIDC_AUTHORIZATION_ENDPOINT).asText(),
                    d.path(OIDC_TOKEN_ENDPOINT).asText(), d.path(OIDC_JWKS_URI).asText(),
                    d.path(OIDC_END_SESSION_ENDPOINT).asText());
            endpoints.set(e);
        }
        return e;
    }

    public String apiAppId() {
        return cfg.apiAppId().filter(s -> !s.isBlank()).orElseThrow(() -> new ApiException(503, NOT_CONFIGURED,
                "ENTRA_API_APP_ID is not set: run entra/setup.sh"));
    }

    public HttpResponse<String> send(final HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new ApiException(503, SIGN_IN_FAILED, "Entra could not be reached: " + e.getMessage());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, SIGN_IN_FAILED, "interrupted while calling Entra");
        }
    }

    public JsonNode read(final String body) {
        try {
            return json.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (final JsonProcessingException _) {
            return json.createObjectNode();
        }
    }
}
