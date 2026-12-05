package com.acmeinsurance.common.log;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.NamedNode;
import org.apache.camel.Route;
import org.apache.camel.StreamCache;
import org.apache.camel.spi.RoutePolicy;
import org.apache.camel.spi.RoutePolicyFactory;
import org.apache.camel.support.RoutePolicySupport;

import io.quarkus.arc.Unremovable;
import io.vertx.core.buffer.Buffer;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

/**
 * The request log's view of Camel REST (InsureDirectory's API, the sync trigger). Camel applies every
 * RoutePolicyFactory bean to every route; the policy acts only on the route the exchange came in by (the REST route,
 * not the direct: route it forwarded to), and only for a logged request. When the exchange begins, platform-http
 * has read the request body, which goes to the request line; when it is done (before platform-http writes the
 * response), the response body is handed over.
 */
// @Singleton, not @ApplicationScoped: Camel looks it up once at startup and keeps it, so no client proxy is
// needed. Unremovable: nothing injects it; Camel finds it in the registry when it starts.
@Singleton
@Unremovable
public final class CamelCapture implements RoutePolicyFactory {

    private final RoutePolicy policy;

    /** A Provider: Camel builds its context at static init, before HttpLog's runtime config exists. */
    public CamelCapture(final Provider<HttpLog> log) {
        this.policy = new Capture(log);
    }

    @Override
    public RoutePolicy createRoutePolicy(final CamelContext camelContext, final String routeId,
                                         final NamedNode route) {
        return policy;
    }

    private static final class Capture extends RoutePolicySupport {

        private final Provider<HttpLog> log;

        Capture(final Provider<HttpLog> log) {
            this.log = log;
        }

        @Override
        public void onExchangeBegin(final Route route, final Exchange exchange) {
            if (route.getRouteId().equals(exchange.getFromRouteId())) {
                HttpExchange.current().ifPresent(ex ->
                        log.get().request(ex, Masking.isText(ex.contentType()) ? body(exchange) : null));
            }
        }

        @Override
        public void onExchangeDone(final Route route, final Exchange exchange) {
            if (route.getRouteId().equals(exchange.getFromRouteId())) {
                HttpExchange.current().ifPresent(ex -> ex.responseBody(body(exchange)));
            }
        }
    }

    /** The body as a String or byte[]; a stream cache is read and reset, so it can still be used. */
    static Object body(final Exchange exchange) {
        final Object body = exchange.getMessage().getBody();
        if (body == null || body instanceof String || body instanceof byte[]) {
            return body;
        }
        if (body instanceof final Buffer b) {
            return b.getBytes();
        }
        if (body instanceof final CharSequence c) {
            return c.toString();
        }
        if (body instanceof final StreamCache cache) {
            try {
                return exchange.getContext().getTypeConverter().tryConvertTo(byte[].class, exchange, cache);
            } finally {
                cache.reset();
            }
        }
        return null;
    }
}
