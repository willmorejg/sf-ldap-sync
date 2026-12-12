package com.acmeinsurance.directory.auth;

import static com.acmeinsurance.common.Constants.GRANT_TYPE_AUTHORIZATION_CODE;
import static com.acmeinsurance.common.Constants.GRANT_TYPE_REFRESH_TOKEN;
import static com.acmeinsurance.common.Constants.HEADER_CONTENT_TYPE;
import static com.acmeinsurance.common.Constants.MEDIA_TYPE_FORM;
import static com.acmeinsurance.common.Constants.OIDC_AUTHORIZATION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_DISCOVERY;
import static com.acmeinsurance.common.Constants.OIDC_END_SESSION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_ISSUER;
import static com.acmeinsurance.common.Constants.OIDC_JWKS_URI;
import static com.acmeinsurance.common.Constants.OIDC_TOKEN_ENDPOINT;
import static com.acmeinsurance.common.Constants.PARAM_ACCESS_TOKEN;
import static com.acmeinsurance.common.Constants.PARAM_CLIENT_ID;
import static com.acmeinsurance.common.Constants.PARAM_CLIENT_SECRET;
import static com.acmeinsurance.common.Constants.PARAM_CODE;
import static com.acmeinsurance.common.Constants.PARAM_CODE_CHALLENGE;
import static com.acmeinsurance.common.Constants.PARAM_CODE_CHALLENGE_METHOD;
import static com.acmeinsurance.common.Constants.PARAM_CODE_VERIFIER;
import static com.acmeinsurance.common.Constants.PARAM_ERROR;
import static com.acmeinsurance.common.Constants.PARAM_ERROR_DESCRIPTION;
import static com.acmeinsurance.common.Constants.PARAM_GRANT_TYPE;
import static com.acmeinsurance.common.Constants.PARAM_REDIRECT_URI;
import static com.acmeinsurance.common.Constants.PARAM_REFRESH_TOKEN;
import static com.acmeinsurance.common.Constants.PARAM_RESPONSE_TYPE;
import static com.acmeinsurance.common.Constants.PARAM_SCOPE;
import static com.acmeinsurance.common.Constants.PARAM_STATE;
import static com.acmeinsurance.common.Constants.PKCE_METHOD_S256;
import static com.acmeinsurance.common.Constants.RESPONSE_TYPE_CODE;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.jboss.logging.Logger;
import org.jose4j.jwa.AlgorithmConstraints;
import org.jose4j.jwk.HttpsJwks;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.resolvers.HttpsJwksVerificationKeyResolver;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.web.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * InsureDirectory as a confidential OpenID Connect client of Microsoft Entra ID (DIRECTORY=entra): the browser signs
 * in on Entra's page (an emailed one-time code), and the code and refresh tokens are redeemed at Entra's token
 * endpoint with the insure-directory app's secret. The access token is for acme-insurance-api; it is verified here
 * (signature from Entra's keys, issuer, audience, expiry) and its roles claim carries the features.
 */
@ApplicationScoped
public class EntraSignIn {

    /** Entra's endpoints, from its OpenID Connect discovery document. */
    public record Endpoints(String issuer, String authorize, String token, String jwks, String endSession) {
    }

    private static final Logger LOG = Logger.getLogger(EntraSignIn.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int CLOCK_SKEW_SECONDS = 60;
    private static final String SIGN_IN_FAILED = "sign_in_failed";
    private static final String NOT_CONFIGURED = "not_configured";
    /** OpenID Connect, a refresh token, and the API whose access token carries the roles. */
    private static final String BASE_SCOPES = "openid offline_access ";
    private static final String API_SCOPE = "/access";
    private static final String API_URI_PREFIX = "api://";
    private static final String POST_LOGOUT_REDIRECT_URI = "post_logout_redirect_uri";

    private final EntraConfig cfg;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final AtomicReference<Endpoints> endpoints = new AtomicReference<>();
    private final AtomicReference<JwtConsumer> consumer = new AtomicReference<>();

    public EntraSignIn(final EntraConfig cfg, final ObjectMapper json) {
        this.cfg = cfg;
        this.json = json;
    }

    /** Entra's sign-in page for this browser: code flow with PKCE (S256). */
    public String authorizeUrl(final String state, final String codeChallenge, final String redirectUri) {
        final Map<String, String> q = new LinkedHashMap<>();
        q.put(PARAM_CLIENT_ID, clientId());
        q.put(PARAM_RESPONSE_TYPE, RESPONSE_TYPE_CODE);
        q.put(PARAM_REDIRECT_URI, redirectUri);
        q.put(PARAM_SCOPE, scope());
        q.put(PARAM_STATE, state);
        q.put(PARAM_CODE_CHALLENGE, codeChallenge);
        q.put(PARAM_CODE_CHALLENGE_METHOD, PKCE_METHOD_S256);
        return endpoints().authorize() + "?" + form(q);
    }

    /**
     * Entra's sign-out page. Entra keeps its own session in the browser, so without this the next sign-in goes
     * straight through. It sends the browser back only to an address registered for the app: the redirect URI.
     */
    public String signOutUrl(final String redirectUri) {
        return endpoints().endSession() + "?" + form(Map.of(POST_LOGOUT_REDIRECT_URI, redirectUri));
    }

    public OAuthClient.Tokens redeemCode(final String code, final String verifier, final String redirectUri) {
        final Map<String, String> f = new LinkedHashMap<>();
        f.put(PARAM_GRANT_TYPE, GRANT_TYPE_AUTHORIZATION_CODE);
        f.put(PARAM_CODE, code);
        f.put(PARAM_REDIRECT_URI, redirectUri);
        f.put(PARAM_CODE_VERIFIER, verifier);
        return tokens(f, null);
    }

    /** Entra re-reads the user: a disabled account, or a role taken away, shows in the next token. */
    public OAuthClient.Tokens refresh(final String refreshToken) {
        final Map<String, String> f = new LinkedHashMap<>();
        f.put(PARAM_GRANT_TYPE, GRANT_TYPE_REFRESH_TOKEN);
        f.put(PARAM_REFRESH_TOKEN, refreshToken);
        return tokens(f, refreshToken);
    }

    private OAuthClient.Tokens tokens(final Map<String, String> grant, final String previousRefresh) {
        final Map<String, String> f = new LinkedHashMap<>(grant);
        f.put(PARAM_CLIENT_ID, clientId());
        f.put(PARAM_CLIENT_SECRET, cfg.directoryClientSecret().filter(s -> !s.isBlank()).orElseThrow(
                () -> new ApiException(503, NOT_CONFIGURED, "ENTRA_DIRECTORY_CLIENT_SECRET is not set")));
        f.put(PARAM_SCOPE, scope());
        final HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(endpoints().token())).timeout(TIMEOUT)
                .header(HEADER_CONTENT_TYPE, MEDIA_TYPE_FORM).POST(HttpRequest.BodyPublishers.ofString(form(f)))
                .build());
        final JsonNode body = read(r.body());
        if (r.statusCode() != 200) {
            LOG.infof("Entra refused the token request: %s (%s)", body.path(PARAM_ERROR).asText(),
                    body.path(PARAM_ERROR_DESCRIPTION).asText().lines().findFirst().orElse(""));
            throw new ApiException(401, SIGN_IN_FAILED, "Entra refused: " + body.path(PARAM_ERROR).asText());
        }
        final String access = body.path(PARAM_ACCESS_TOKEN).asText(null);
        final JwtClaims claims = verify(access);
        try {
            return new OAuthClient.Tokens(access, body.path(PARAM_REFRESH_TOKEN).asText(previousRefresh), claims,
                    Instant.ofEpochSecond(claims.getExpirationTime().getValue()));
        } catch (final MalformedClaimException _) {
            throw new ApiException(401, SIGN_IN_FAILED, "access token without exp");
        }
    }

    /** Signature (RS256, a key Entra publishes), issuer, audience (acme-insurance-api) and expiry. */
    JwtClaims verify(final String token) {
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

    private String clientId() {
        return cfg.directoryClientId().filter(s -> !s.isBlank()).orElseThrow(() -> new ApiException(503,
                NOT_CONFIGURED, "ENTRA_DIRECTORY_CLIENT_ID is not set: run entra/setup.sh"));
    }

    private String apiAppId() {
        return cfg.apiAppId().filter(s -> !s.isBlank()).orElseThrow(() -> new ApiException(503, NOT_CONFIGURED,
                "ENTRA_API_APP_ID is not set: run entra/setup.sh"));
    }

    private String scope() {
        return BASE_SCOPES + API_URI_PREFIX + apiAppId() + API_SCOPE;
    }

    private HttpResponse<String> send(final HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new ApiException(503, SIGN_IN_FAILED, "Entra could not be reached: " + e.getMessage());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, SIGN_IN_FAILED, "interrupted while calling Entra");
        }
    }

    private JsonNode read(final String body) {
        try {
            return json.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (final JsonProcessingException _) {
            return json.createObjectNode();
        }
    }

    private static String form(final Map<String, String> values) {
        return values.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }
}
