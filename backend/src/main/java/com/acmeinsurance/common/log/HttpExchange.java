package com.acmeinsurance.common.log;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.smallrye.common.vertx.ContextLocals;

/**
 * One logged request, kept in the request's Vert.x context (as Quarkus keeps the MDC), so whichever part of the app
 * answers it (Quarkus REST, a Camel REST route) can hand over the request body it read and its response body, on
 * whatever thread it runs.
 */
public final class HttpExchange {

    private static final String CONTEXT_KEY = HttpExchange.class.getName();

    private final String traceId;
    private final ClientAddress address;
    private final String method;
    private final String url;
    private final long startNanos;
    private final String contentType;
    private final String contentLength;
    private final AtomicBoolean requestLogged = new AtomicBoolean();
    private final AtomicReference<Object> responseBody = new AtomicReference<>();

    /** The request's Content-Type and Content-Length headers (either may be null). */
    record Request(String method, String url, String contentType, String contentLength) {
    }

    HttpExchange(final String traceId, final ClientAddress address, final Request request, final long startNanos) {
        this.traceId = traceId;
        this.address = address;
        this.method = request.method();
        this.url = request.url();
        this.contentType = request.contentType();
        this.contentLength = request.contentLength();
        this.startNanos = startNanos;
    }

    /** The request being answered on this thread's Vert.x context, if it is logged. */
    public static Optional<HttpExchange> current() {
        try {
            return ContextLocals.get(CONTEXT_KEY);
        } catch (final UnsupportedOperationException | IllegalStateException _) {
            return Optional.empty(); // not on a request's (duplicated) context
        }
    }

    void bind() {
        ContextLocals.put(CONTEXT_KEY, this);
    }

    public String traceId() {
        return traceId;
    }

    ClientAddress address() {
        return address;
    }

    String method() {
        return method;
    }

    /** Path and query, masked. */
    String url() {
        return url;
    }

    long startNanos() {
        return startNanos;
    }

    String contentType() {
        return contentType;
    }

    String contentLength() {
        return contentLength;
    }

    /** True the first time only: the request line is written once, by whichever part of the app gets there first. */
    boolean markRequestLogged() {
        return requestLogged.compareAndSet(false, true);
    }

    /** The entity as sent: a String or byte[] (anything else is not logged). */
    public void responseBody(final Object body) {
        responseBody.set(body);
    }

    Object responseBody() {
        return responseBody.get();
    }
}
