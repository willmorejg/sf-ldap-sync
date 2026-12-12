package com.acmeinsurance.directory.auth;

import static com.acmeinsurance.common.Constants.GRANT_TYPE_AUTHORIZATION_CODE;
import static com.acmeinsurance.common.Constants.GRANT_TYPE_REFRESH_TOKEN;
import static com.acmeinsurance.common.Constants.HEADER_CONTENT_TYPE;
import static com.acmeinsurance.common.Constants.MEDIA_TYPE_FORM;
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

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import org.jboss.logging.Logger;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraTokens;
import com.acmeinsurance.common.web.ApiException;
import com.fasterxml.jackson.databind.JsonNode;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * InsureDirectory as a confidential OpenID Connect client of Microsoft Entra ID (DIRECTORY=entra): the browser signs
 * in on Entra's page (an emailed one-time code), and the code and refresh tokens are redeemed at Entra's token
 * endpoint with the insure-directory app's secret. The access token is for acme-insurance-api; it is verified
 * ({@link EntraTokens}) and its roles claim carries the features.
 */
@ApplicationScoped
public class EntraSignIn {

    private static final Logger LOG = Logger.getLogger(EntraSignIn.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final String SIGN_IN_FAILED = "sign_in_failed";
    private static final String NOT_CONFIGURED = "not_configured";
    /** OpenID Connect, a refresh token, and the API whose access token carries the roles. */
    private static final String BASE_SCOPES = "openid offline_access ";
    private static final String API_SCOPE = "/access";
    private static final String API_URI_PREFIX = "api://";
    private static final String POST_LOGOUT_REDIRECT_URI = "post_logout_redirect_uri";

    private final EntraConfig cfg;
    private final EntraTokens entra;

    public EntraSignIn(final EntraConfig cfg, final EntraTokens entra) {
        this.cfg = cfg;
        this.entra = entra;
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
        return entra.endpoints().authorize() + "?" + form(q);
    }

    /**
     * Entra's sign-out page. Entra keeps its own session in the browser, so without this the next sign-in goes
     * straight through. It sends the browser back only to an address registered for the app: the redirect URI.
     */
    public String signOutUrl(final String redirectUri) {
        return entra.endpoints().endSession() + "?" + form(Map.of(POST_LOGOUT_REDIRECT_URI, redirectUri));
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
        final HttpResponse<String> r = entra.send(HttpRequest.newBuilder(URI.create(entra.endpoints().token()))
                .timeout(TIMEOUT).header(HEADER_CONTENT_TYPE, MEDIA_TYPE_FORM)
                .POST(HttpRequest.BodyPublishers.ofString(form(f)))
                .build());
        final JsonNode body = entra.read(r.body());
        if (r.statusCode() != 200) {
            LOG.infof("Entra refused the token request: %s (%s)", body.path(PARAM_ERROR).asText(),
                    body.path(PARAM_ERROR_DESCRIPTION).asText().lines().findFirst().orElse(""));
            throw new ApiException(401, SIGN_IN_FAILED, "Entra refused: " + body.path(PARAM_ERROR).asText());
        }
        final String access = body.path(PARAM_ACCESS_TOKEN).asText(null);
        final JwtClaims claims = entra.verify(access);
        try {
            return new OAuthClient.Tokens(access, body.path(PARAM_REFRESH_TOKEN).asText(previousRefresh), claims,
                    Instant.ofEpochSecond(claims.getExpirationTime().getValue()));
        } catch (final MalformedClaimException _) {
            throw new ApiException(401, SIGN_IN_FAILED, "access token without exp");
        }
    }

    private String clientId() {
        return cfg.directoryClientId().filter(s -> !s.isBlank()).orElseThrow(() -> new ApiException(503,
                NOT_CONFIGURED, "ENTRA_DIRECTORY_CLIENT_ID is not set: run entra/setup.sh"));
    }

    private String scope() {
        return BASE_SCOPES + API_URI_PREFIX + entra.apiAppId() + API_SCOPE;
    }

    private static String form(final Map<String, String> values) {
        return values.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }
}
