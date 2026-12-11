package com.acmeinsurance.common.graph;

import static com.acmeinsurance.common.Constants.GRANT_TYPE_CLIENT_CREDENTIALS;
import static com.acmeinsurance.common.Constants.GRAPH_ERROR_CODE;
import static com.acmeinsurance.common.Constants.GRAPH_NEXT_LINK;
import static com.acmeinsurance.common.Constants.GRAPH_VALUE;
import static com.acmeinsurance.common.Constants.HEADER_AUTHORIZATION;
import static com.acmeinsurance.common.Constants.HEADER_CONTENT_TYPE;
import static com.acmeinsurance.common.Constants.HEADER_RETRY_AFTER;
import static com.acmeinsurance.common.Constants.JSON_ERROR;
import static com.acmeinsurance.common.Constants.JSON_MESSAGE;
import static com.acmeinsurance.common.Constants.MEDIA_TYPE_FORM;
import static com.acmeinsurance.common.Constants.MEDIA_TYPE_JSON;
import static com.acmeinsurance.common.Constants.PARAM_ACCESS_TOKEN;
import static com.acmeinsurance.common.Constants.PARAM_CLIENT_ID;
import static com.acmeinsurance.common.Constants.PARAM_CLIENT_SECRET;
import static com.acmeinsurance.common.Constants.PARAM_ERROR_DESCRIPTION;
import static com.acmeinsurance.common.Constants.PARAM_EXPIRES_IN;
import static com.acmeinsurance.common.Constants.PARAM_GRANT_TYPE;
import static com.acmeinsurance.common.Constants.PARAM_SCOPE;
import static com.acmeinsurance.common.Constants.TOKEN_TYPE_BEARER;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

/**
 * A small Microsoft Graph client: the app's own token (client credentials, cached until a minute before it
 * expires), JSON in and out, paging through {@code @odata.nextLink}, and a few retries when Graph throttles (429)
 * or is briefly unavailable (503, 504). Paths are relative to the Graph URL, for example {@code /users/{id}}.
 */
public final class GraphClient {

    /** Where to get tokens and send requests; values are null when not configured. */
    public record Settings(String tokenUrl, String graphUrl, String scope, String clientId, String clientSecret) {
    }

    private static final Logger LOG = Logger.getLogger(GraphClient.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Duration EARLY = Duration.ofSeconds(60);
    private static final Duration MAX_WAIT = Duration.ofSeconds(10);
    private static final int ATTEMPTS = 3;
    private static final String HTTP_GET = "GET";
    private static final String HTTP_POST = "POST";
    private static final String HTTP_PATCH = "PATCH";
    private static final String HTTP_DELETE = "DELETE";
    /** Advanced queries ($count, $search, some $filter forms) need it; harmless on the others. */
    private static final String HEADER_CONSISTENCY = "ConsistencyLevel";
    private static final String EVENTUAL = "eventual";

    private final Settings settings;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private String token;
    private Instant tokenExpires = Instant.EPOCH;

    public GraphClient(final Settings settings, final ObjectMapper json) {
        this.settings = settings;
        this.json = json;
    }

    public JsonNode get(final String path) {
        return send(HTTP_GET, url(path), null);
    }

    /** Every item of a collection, following nextLink, up to {@code max} items. */
    public List<JsonNode> list(final String path, final int max) {
        final List<JsonNode> out = new ArrayList<>();
        String next = url(path);
        while (next != null && out.size() < max) {
            final JsonNode page = send(HTTP_GET, next, null);
            for (final JsonNode item : page.path(GRAPH_VALUE)) {
                if (out.size() < max) {
                    out.add(item);
                }
            }
            next = page.hasNonNull(GRAPH_NEXT_LINK) ? page.get(GRAPH_NEXT_LINK).asText() : null;
        }
        return out;
    }

    public JsonNode post(final String path, final Object body) {
        return send(HTTP_POST, url(path), body);
    }

    public void patch(final String path, final Object body) {
        send(HTTP_PATCH, url(path), body);
    }

    public void delete(final String path) {
        send(HTTP_DELETE, url(path), null);
    }

    /** Encodes one query value, for example a $filter expression. */
    public static String encode(final String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** A string literal in a $filter expression: single quotes doubled. */
    public static String literal(final String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private String url(final String path) {
        if (settings.graphUrl() == null) {
            throw new IllegalStateException("entra.graph-url is not set");
        }
        return settings.graphUrl() + path;
    }

    private JsonNode send(final String method, final String url, final Object body) {
        final String payload = body == null ? null : write(body);
        for (int attempt = 1; ; attempt++) {
            final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
                    .header(HEADER_AUTHORIZATION, TOKEN_TYPE_BEARER + " " + token())
                    .header(HEADER_CONSISTENCY, EVENTUAL);
            if (payload != null) {
                b.header(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON);
            }
            b.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            final HttpResponse<String> r = exchange(b.build());
            final int status = r.statusCode();
            // 404 on a write: the object it names may be seconds old and not on every replica yet.
            if ((status == 429 || status == 503 || status == 504 || status == 404 && !HTTP_GET.equals(method))
                    && attempt < ATTEMPTS) {
                pause(r, attempt);
                continue;
            }
            if (status >= 400) {
                throw failure(r);
            }
            return read(r.body());
        }
    }

    private synchronized String token() {
        if (token != null && Instant.now().plus(EARLY).isBefore(tokenExpires)) {
            return token;
        }
        if (settings.tokenUrl() == null || settings.clientId() == null || settings.clientSecret() == null) {
            throw new IllegalStateException("DIRECTORY=entra needs entra.tenant-id, entra.client-id and "
                    + "entra.client-secret (ENTRA_TENANT_ID, ENTRA_CLIENT_ID, ENTRA_CLIENT_SECRET): "
                    + "run entra/setup.sh");
        }
        final Map<String, String> form = new LinkedHashMap<>();
        form.put(PARAM_GRANT_TYPE, GRANT_TYPE_CLIENT_CREDENTIALS);
        form.put(PARAM_CLIENT_ID, settings.clientId());
        form.put(PARAM_CLIENT_SECRET, settings.clientSecret());
        form.put(PARAM_SCOPE, settings.scope());
        final String body = form.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
        final HttpResponse<String> r = exchange(HttpRequest.newBuilder(URI.create(settings.tokenUrl()))
                .timeout(TIMEOUT).header(HEADER_CONTENT_TYPE, MEDIA_TYPE_FORM)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
        if (r.statusCode() != 200) {
            throw failure(r);
        }
        final JsonNode t = read(r.body());
        token = t.path(PARAM_ACCESS_TOKEN).asText(null);
        tokenExpires = Instant.now().plusSeconds(t.path(PARAM_EXPIRES_IN).asLong(0));
        if (token == null) {
            throw new GraphException(502, null, "The token endpoint answered without an access token");
        }
        return token;
    }

    private HttpResponse<String> exchange(final HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new GraphException("Microsoft Graph could not be reached: " + e.getMessage(), e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GraphException("Interrupted while calling Microsoft Graph", e);
        }
    }

    /** Waits as long as Retry-After asks (at most 10 seconds), or 1, 2, 4... seconds without it. */
    private static void pause(final HttpResponse<String> r, final int attempt) {
        long seconds = 1L << (attempt - 1);
        try {
            seconds = Long.parseLong(r.headers().firstValue(HEADER_RETRY_AFTER).orElse(String.valueOf(seconds)));
        } catch (final NumberFormatException _) {
            // an HTTP date: keep the default
        }
        final long millis = Math.min(Duration.ofSeconds(Math.max(seconds, 0)).toMillis(), MAX_WAIT.toMillis());
        LOG.infof("Microsoft Graph answered %d; retrying in %d ms", r.statusCode(), millis);
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GraphException("Interrupted while waiting to retry Microsoft Graph", e);
        }
    }

    /** Graph's error body {"error": {"code", "message"}}, or the token endpoint's {"error", "error_description"}. */
    private GraphException failure(final HttpResponse<String> r) {
        final JsonNode b = read(r.body());
        final JsonNode e = b.path(JSON_ERROR);
        final String code = e.isObject() ? e.path(GRAPH_ERROR_CODE).asText(null) : e.asText(null);
        final String message = e.isObject() ? e.path(JSON_MESSAGE).asText(null) : b.path(PARAM_ERROR_DESCRIPTION)
                .asText(null);
        return new GraphException(r.statusCode(), code, message == null || message.isBlank()
                ? "Microsoft Graph answered " + r.statusCode() : message);
    }

    private JsonNode read(final String body) {
        if (body == null || body.isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            return json.readTree(body);
        } catch (final JsonProcessingException _) {
            return MissingNode.getInstance();
        }
    }

    private String write(final Object body) {
        try {
            return json.writeValueAsString(body);
        } catch (final JsonProcessingException e) {
            throw new IllegalArgumentException("not JSON: " + e.getOriginalMessage(), e);
        }
    }
}
