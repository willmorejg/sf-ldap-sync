package com.acmeinsurance.common.log;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;

import org.jboss.resteasy.reactive.server.ServerRequestFilter;
import org.jboss.resteasy.reactive.server.ServerResponseFilter;
import org.jboss.resteasy.reactive.server.WithFormRead;
import org.jboss.resteasy.reactive.server.core.ResteasyReactiveRequestContext;
import org.jboss.resteasy.reactive.server.core.multipart.FormData;
import org.jboss.resteasy.reactive.server.multipart.FormValue;
import org.jboss.resteasy.reactive.server.spi.ResteasyReactiveContainerRequestContext;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.MediaType;

/**
 * The request log's view of Quarkus REST (the token service).
 * <ul>
 * <li>Request: a filter that runs once Quarkus REST has read and parsed a form body ({@code @WithFormRead}, also
 * for endpoints that declare no form parameter): the form fields, or an entity Quarkus REST already holds in
 * memory, which is put back for the resource method. Any other body (JSON to a Quarkus REST endpoint, which these
 * endpoints do not take) is not read here, and the log only describes it.</li>
 * <li>Response: the entity. Strings and byte arrays as they are; other entities of a JSON response (or of one whose
 * type is not set yet: Response.ok(map) under @Produces JSON) written with the app's ObjectMapper, as Quarkus REST
 * writes them. Templates and streams are left out: HttpLog only describes such bodies.</li>
 * </ul>
 */
// @Singleton, not @ApplicationScoped: Quarkus REST builds its filters at static init and calls them directly,
// a client proxy would add nothing.
@Singleton
public final class RestCapture {

    /** A Provider: Quarkus REST builds its filters at static init, before HttpLog's runtime config exists. */
    private final Provider<HttpLog> log;
    private final ObjectMapper json;

    public RestCapture(final Provider<HttpLog> log, final ObjectMapper json) {
        this.log = log;
        this.json = json;
    }

    @ServerRequestFilter
    @WithFormRead
    public void request(final ResteasyReactiveContainerRequestContext req) {
        HttpExchange.current()
                .ifPresent(ex -> log.get().request(ex, Masking.isText(ex.contentType()) ? body(req) : null));
    }

    @ServerResponseFilter
    public void response(final ContainerResponseContext res) {
        if (res.hasEntity()) {
            HttpExchange.current().ifPresent(ex -> ex.responseBody(entity(res.getEntity(), res.getMediaType())));
        }
    }

    /** The body Quarkus REST read: form fields, or a buffered entity; null when neither is at hand. */
    private static Object body(final ResteasyReactiveContainerRequestContext req) {
        if (req.getServerRequestContext() instanceof final ResteasyReactiveRequestContext rc
                && rc.getFormData() != null) {
            return form(rc.getFormData());
        }
        if (req.getEntityStream() instanceof final ByteArrayInputStream in) {
            final byte[] bytes = in.readAllBytes();
            req.setEntityStream(new ByteArrayInputStream(bytes));
            return bytes;
        }
        return null;
    }

    /** Form fields back in their URL-encoded form; file parts by name only. */
    private static String form(final FormData data) {
        final StringJoiner out = new StringJoiner("&");
        for (final String name : data) {
            for (final FormValue v : data.get(name)) {
                final String value = v.isFileItem() ? "[file]" : v.getValue();
                out.add(encode(name) + "=" + encode(value));
            }
        }
        return out.toString();
    }

    private static String encode(final String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private Object entity(final Object entity, final MediaType type) {
        if (entity instanceof String || entity instanceof byte[]) {
            return entity;
        }
        if (type != null && !Masking.isJson(type.toString())) {
            return null;
        }
        try {
            return json.writeValueAsString(entity);
        } catch (final JsonProcessingException | IllegalArgumentException _) {
            return null;
        }
    }
}
