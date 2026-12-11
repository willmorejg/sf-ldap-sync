package com.acmeinsurance.common.graph;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** The Graph client, built from entra.* (unset values make the first call fail with a clear message). */
@ApplicationScoped
public class GraphProducer {

    private static final String TOKEN_PATH = "/oauth2/v2.0/token";

    @Produces
    // @Singleton, not @ApplicationScoped: GraphClient is final, so it has no client proxy, and it is made only
    // when the Entra store first needs it.
    @Singleton
    GraphClient graph(final EntraConfig cfg, final ObjectMapper json) {
        final String tokenUrl = cfg.tenantId().map(t -> cfg.authorityUrl() + "/" + t + TOKEN_PATH).orElse(null);
        return new GraphClient(new GraphClient.Settings(tokenUrl, cfg.graphUrl(), cfg.graphScope(),
                cfg.clientId().orElse(null), cfg.clientSecret().orElse(null)), json);
    }
}
