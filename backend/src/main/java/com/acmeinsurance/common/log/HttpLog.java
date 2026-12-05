package com.acmeinsurance.common.log;

import static com.acmeinsurance.common.Constants.HEADER_CONTENT_TYPE;
import static com.acmeinsurance.common.Constants.HEADER_FORWARDED;
import static com.acmeinsurance.common.Constants.HEADER_FORWARDED_FOR;
import static com.acmeinsurance.common.Constants.HEADER_TRACEPARENT;
import static com.acmeinsurance.common.Constants.HEADER_TRACE_ID;
import static com.acmeinsurance.common.Constants.JSON_ERROR;
import static com.acmeinsurance.common.Constants.JSON_MESSAGE;
import static com.acmeinsurance.common.Constants.PARAM_ERROR_DESCRIPTION;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.netty.handler.codec.http.HttpResponseStatus;
import io.quarkus.runtime.configuration.MemorySize;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.net.SocketAddress;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;

/**
 * Logs every request to the API paths ({@code http-log.paths}) and its response, at INFO, as two lines that share
 * a trace ID:
 * <pre>
 * --&gt; POST /oauth2/token client=203.0.113.7 (via 10.0.0.2) body=grant_type=password&amp;password=****
 * &lt;-- 400 POST /oauth2/token 12 ms body={"error":"invalid_grant",...} message=Invalid username or password
 * </pre>
 * The trace ID goes in the MDC (traceId, with clientIp) for every line logged while the request is answered, and in
 * the X-Trace-Id response header. It is the caller's when it sends a W3C traceparent header. Bodies are masked
 * ({@link Masking}) and cut to {@code http-log.max-body-length}; binary ones (PDF uploads, images) and HTML pages
 * are only described. The response body comes from {@link RestResponseCapture} (Quarkus REST) or
 * {@link CamelResponseCapture} (Camel REST); a response neither produced (a 404 from Vert.x) has none.
 * <p>
 * It runs at the Vert.x level, ahead of Quarkus REST and Camel, so both are logged the same way. Text bodies are
 * read here with a Vert.x BodyHandler; Quarkus REST and Camel's platform-http take the body that was read.
 */
@Singleton
public final class HttpLog {

    private static final Logger LOG = Logger.getLogger(HttpLog.class);
    /** Ahead of WebFilters (-100), Quarkus REST and Camel. */
    private static final int ORDER = -2000;
    /** MDC keys: on every line logged while a request is answered (JSON: under "mdc"). */
    static final String MDC_TRACE_ID = "traceId";
    static final String MDC_CLIENT_IP = "clientIp";
    private static final String MDC_STATUS = "httpStatus";
    private static final String MDC_DURATION = "durationMs";
    private static final int FIRST_ERROR_STATUS = 400;
    private static final String MAX_BODY_SIZE = "quarkus.http.limits.max-body-size";

    private final HttpLogConfig cfg;
    private final ObjectMapper json;
    private final Masking masking;
    private final BodyHandler bodies;

    public HttpLog(final HttpLogConfig cfg, final ObjectMapper json) {
        this.cfg = cfg;
        this.json = json;
        this.masking = new Masking(json, cfg.maskedKeys().orElse(List.of()));
        // The same limit as Quarkus's own body handling. Text bodies only (see begin), so no uploads to store; form
        // fields stay out of the query parameters.
        final long limit = ConfigProvider.getConfig().getValue(MAX_BODY_SIZE, MemorySize.class).asLongValue();
        this.bodies = BodyHandler.create(false).setBodyLimit(limit).setMergeFormAttributes(false);
    }

    void routes(@Observes final Router router) {
        if (cfg.enabled()) {
            router.route().order(ORDER).handler(this::begin);
            router.route().order(ORDER + 1).handler(this::request);
        }
    }

    /** Starts the exchange: trace ID, client address, MDC, response header; reads a text body. */
    void begin(final RoutingContext rc) {
        if (HttpExchange.current().isPresent() || !logged(rc.normalizedPath())) {
            rc.next();
            return;
        }
        final HttpServerRequest req = rc.request();
        final SocketAddress remote = req.remoteAddress();
        final HttpExchange ex = new HttpExchange(TraceIds.from(req.getHeader(HEADER_TRACEPARENT)),
                ClientAddress.of(req.getHeader(HEADER_FORWARDED_FOR), req.getHeader(HEADER_FORWARDED),
                        remote == null ? null : remote.hostAddress()),
                req.method().name(), sanitize(masking.url(req.uri())), System.nanoTime());
        ex.bind();
        MDC.put(MDC_TRACE_ID, ex.traceId());
        MDC.put(MDC_CLIENT_IP, ex.address().client());
        rc.response().putHeader(HEADER_TRACE_ID, ex.traceId());
        rc.addEndHandler(ar -> response(rc, ex, ar.succeeded()));
        if (Masking.isText(req.getHeader(HEADER_CONTENT_TYPE))) {
            bodies.handle(rc); // calls rc.next() once the body is in
        } else {
            rc.next();
        }
    }

    /** The request line, once a text body has been read. */
    void request(final RoutingContext rc) {
        HttpExchange.current().filter(HttpExchange::markRequestLogged).ifPresent(ex -> {
            final String body = requestBody(rc);
            LOG.infof("--> %s %s client=%s%s", ex.method(), ex.url(), client(ex.address()),
                    body == null ? "" : " body=" + body);
        });
        rc.next();
    }

    private void response(final RoutingContext rc, final HttpExchange ex, final boolean sent) {
        final int status = rc.response().getStatusCode();
        final long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ex.startNanos());
        final String contentType = rc.response().headers().get(HttpHeaders.CONTENT_TYPE);
        final String masked = responseText(ex.responseBody(), contentType);
        final StringBuilder line = new StringBuilder()
                .append("<-- ").append(status).append(' ').append(ex.method()).append(' ').append(ex.url())
                .append(' ').append(ms).append(" ms");
        final String body = masked == null ? described(contentType, rc.response().bytesWritten()) : cut(masked);
        if (body != null) {
            line.append(" body=").append(body);
        }
        final String message = sent ? message(status, contentType, masked) : "connection closed before the end";
        if (message != null) {
            line.append(" message=").append(sanitize(message));
        }
        MDC.put(MDC_TRACE_ID, ex.traceId());
        MDC.put(MDC_CLIENT_IP, ex.address().client());
        MDC.put(MDC_STATUS, String.valueOf(status));
        MDC.put(MDC_DURATION, String.valueOf(ms));
        try {
            LOG.info(line.toString());
        } finally {
            MDC.remove(MDC_STATUS);
            MDC.remove(MDC_DURATION);
            MDC.remove(MDC_TRACE_ID);
            MDC.remove(MDC_CLIENT_IP);
        }
    }

    boolean logged(final String path) {
        return path != null && under(path, cfg.paths()) && !under(path, cfg.excludePaths().orElse(List.of()));
    }

    /** True when the path is one of the prefixes or below one; / is every path. */
    private static boolean under(final String path, final List<String> prefixes) {
        for (final String p : prefixes) {
            if (path.equals(p) || path.startsWith(p.endsWith("/") ? p : p + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String client(final ClientAddress a) {
        return a.forwarded() ? a.client() + " (via " + a.peer() + ")" : a.client();
    }

    private String requestBody(final RoutingContext rc) {
        final String contentType = rc.request().getHeader(HEADER_CONTENT_TYPE);
        if (Masking.isText(contentType)) {
            final String text = rc.body().asString(StandardCharsets.UTF_8.name());
            return text == null || text.isEmpty() ? null : cut(sanitize(masking.body(contentType, text)));
        }
        final String length = rc.request().getHeader(HttpHeaders.CONTENT_LENGTH);
        if (contentType == null && length == null) {
            return null;
        }
        return "[binary " + sanitize(Masking.mediaType(contentType)) + ", "
                + (length == null ? "length not given" : sanitize(length) + " bytes") + "]";
    }

    /** The response body as masked text, or null when there is none or it is not text. */
    private String responseText(final Object body, final String contentType) {
        if (body == null || !Masking.isText(contentType) || Masking.isHtml(contentType)) {
            return null;
        }
        final String text = body instanceof final byte[] b ? new String(b, StandardCharsets.UTF_8) : body.toString();
        return text.isEmpty() ? null : sanitize(masking.body(contentType, text));
    }

    /** What a body not logged as text was: an HTML page, binary content, or text no capture handed over. */
    private static String described(final String contentType, final long bytes) {
        if (bytes <= 0) {
            return null;
        }
        final String kind;
        if (Masking.isHtml(contentType)) {
            kind = "html page";
        } else if (Masking.isText(contentType)) {
            kind = Masking.mediaType(contentType) + " not captured";
        } else {
            kind = "binary " + Masking.mediaType(contentType);
        }
        return "[" + kind + ", " + bytes + " bytes]";
    }

    /** For errors: the JSON error description (token service) or message (API), else the status's reason. */
    private String message(final int status, final String contentType, final String masked) {
        if (status < FIRST_ERROR_STATUS) {
            return null;
        }
        if (masked != null && Masking.isJson(contentType)) {
            try {
                final JsonNode n = json.readTree(masked);
                for (final String field : List.of(PARAM_ERROR_DESCRIPTION, JSON_MESSAGE, JSON_ERROR)) {
                    if (n != null && n.path(field).isTextual()) {
                        return n.path(field).asText();
                    }
                }
            } catch (final JsonProcessingException _) {
                // not JSON after all: fall back to the reason phrase
            }
        }
        return HttpResponseStatus.valueOf(status).reasonPhrase();
    }

    private String cut(final String s) {
        final int max = cfg.maxBodyLength();
        return s.length() <= max ? s : s.substring(0, max) + "... (" + s.length() + " chars)";
    }

    /** Control characters escaped, so a value can never start a new log line. */
    static String sanitize(final String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (c < ' ' || c == '\u007f') {
                if (out == null) {
                    out = new StringBuilder(s.length() + 16).append(s, 0, i);
                }
                out.append(switch (c) {
                    case '\n' -> "\\n";
                    case '\r' -> "\\r";
                    case '\t' -> "\\t";
                    default -> String.format("\\u%04x", (int) c);
                });
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }
}
