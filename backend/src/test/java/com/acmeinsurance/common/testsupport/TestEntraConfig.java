package com.acmeinsurance.common.testsupport;

import java.util.Optional;

import com.acmeinsurance.common.graph.EntraConfig;

/** An EntraConfig pointing at a FakeGraph, for plain unit tests. */
public record TestEntraConfig(FakeGraph graph) implements EntraConfig {

    @Override
    public Optional<String> tenantId() {
        return Optional.of(FakeGraph.TENANT);
    }

    @Override
    public Optional<String> domain() {
        return Optional.of(FakeGraph.DOMAIN);
    }

    @Override
    public Optional<String> clientId() {
        return Optional.of(FakeGraph.CLIENT_ID);
    }

    @Override
    public Optional<String> clientSecret() {
        return Optional.of(FakeGraph.CLIENT_SECRET);
    }

    @Override
    public Optional<String> apiAppId() {
        return Optional.of(FakeGraph.API_APP_ID);
    }

    @Override
    public String tokenPath() {
        return "/oauth2/v2.0/token";
    }

    @Override
    public String authorityUrl() {
        return graph.base();
    }

    @Override
    public Optional<String> authority() {
        return Optional.of(graph.base() + "/" + FakeGraph.TENANT);
    }

    @Override
    public Optional<String> directoryClientId() {
        return Optional.of(FakeGraph.SIGN_IN_CLIENT_ID);
    }

    @Override
    public Optional<String> directoryClientSecret() {
        return Optional.of(FakeGraph.SIGN_IN_CLIENT_SECRET);
    }

        @Override
    public String graphUrl() {
        return graph.graphUrl();
    }

    @Override
    public String graphScope() {
        return "https://graph.microsoft.com/.default";
    }

    @Override
    public boolean emailSignIn() {
        return true;
    }
}
