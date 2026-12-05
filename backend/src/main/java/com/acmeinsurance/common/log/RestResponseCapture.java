package com.acmeinsurance.common.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.Provider;

/**
 * Hands the entity of a Quarkus REST response (the token service) to the request log. Strings and byte arrays are
 * passed as they are; other entities of a JSON response are written with the app's ObjectMapper, as Quarkus REST
 * writes them, and so are those whose type is not set yet (Response.ok(map) under @Produces JSON). Anything else
 * (templates, streams) is left out: HttpLog only describes such bodies.
 */
@Provider
public final class RestResponseCapture implements ContainerResponseFilter {

    private final ObjectMapper json;

    public RestResponseCapture(final ObjectMapper json) {
        this.json = json;
    }

    @Override
    public void filter(final ContainerRequestContext req, final ContainerResponseContext res) {
        if (res.hasEntity()) {
            HttpExchange.current().ifPresent(ex -> ex.responseBody(entity(res.getEntity(), res.getMediaType())));
        }
    }

    private Object entity(final Object entity, final MediaType type) {
        if (entity instanceof String || entity instanceof byte[]) {
            return entity;
        }
        // No type yet: Response.ok(map) on a method that @Produces JSON (the token endpoint).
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
