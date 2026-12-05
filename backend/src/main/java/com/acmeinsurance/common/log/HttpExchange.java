package com.acmeinsurance.common.log;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.smallrye.common.vertx.ContextLocals;

/**
 * One logged request, kept in the request's Vert.x context (as Quarkus keeps the MDC), so whichever part of the app
 * answers it (Quarkus REST, a Camel REST route) can hand over its response body, on whatever thread it runs.
 */
public final class HttpExchange {

    private static final String CONTEXT_KEY = HttpExchange.class.getName();

    private final String traceId;
    private final ClientAddress address;
    private final String method;
    private final String url;
    private final long startNanos;
    private final AtomicBoolean requestLogged = new AtomicBoolean();
    private final AtomicReference<Object> responseBody = new AtomicReference<>();

    HttpExchange(final String traceId, final ClientAddress address, final String method, final String url,
                 final long startNanos) {
        this.traceId = traceId;
        this.address = address;
        this.method = method;
        this.url = url;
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

    /** True the first time only: a rerouted request passes the log's routes again. */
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
