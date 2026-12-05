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
import jakarta.inject.Singleton;

/**
 * Hands the body of a Camel REST response (InsureDirectory's API, the sync trigger) to the request log. Camel
 * applies every RoutePolicyFactory bean to every route; the policy acts only when the route that finished is the
 * one the exchange came in by (the REST route, not the direct: route it forwarded to), and only for a logged
 * request. A route's policies finish before platform-http writes the response.
 */
// Unremovable: nothing injects it; Camel finds it in the registry when it starts.
@Singleton
@Unremovable
public final class CamelResponseCapture implements RoutePolicyFactory {

    private static final RoutePolicy POLICY = new Capture();

    @Override
    public RoutePolicy createRoutePolicy(final CamelContext camelContext, final String routeId,
                                         final NamedNode route) {
        return POLICY;
    }

    private static final class Capture extends RoutePolicySupport {

        @Override
        public void onExchangeDone(final Route route, final Exchange exchange) {
            if (route.getRouteId().equals(exchange.getFromRouteId())) {
                HttpExchange.current().ifPresent(ex -> ex.responseBody(body(exchange)));
            }
        }
    }

    /** The body as a String or byte[]; a stream cache is read and reset, so it can still be sent. */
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
