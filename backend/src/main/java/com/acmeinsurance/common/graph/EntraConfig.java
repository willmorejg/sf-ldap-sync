package com.acmeinsurance.common.graph;

import java.util.Optional;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The Microsoft Entra tenant ({@code entra.*}), used when DIRECTORY=entra. Everything is optional so the app starts
 * with DIRECTORY=ldap and nothing set; the first Graph call says what is missing. entra/setup.sh writes the values to
 * .env. See docs/entra.md.
 */
@ConfigMapping(prefix = "entra")
public interface EntraConfig {

    /** Directory (tenant) ID, a GUID. */
    Optional<String> tenantId();

    /** The tenant's primary domain, for example acmeinsurance.onmicrosoft.com: new users' sign-in names end in it. */
    Optional<String> domain();

    /** The backend's own app registration (acme-directory-backend): it calls Graph with application permissions. */
    Optional<String> clientId();

    Optional<String> clientSecret();

    /**
     * Application (client) ID of acme-insurance-api, the app registration that owns the directory extensions and
     * whose app roles are the features.
     */
    Optional<String> apiAppId();

    /** Where tokens come from; the tenant ID and {@link #tokenPath} are appended. */
    @WithDefault("https://login.microsoftonline.com")
    String authorityUrl();

    /** The token endpoint's path below the tenant. */
    @WithDefault("/oauth2/v2.0/token")
    String tokenPath();

    /**
     * Where people sign in (step 3): the External ID authority, https://{subdomain}.ciamlogin.com/{tenant ID}.
     * entra/setup.sh writes it as ENTRA_AUTHORITY.
     */
    Optional<String> authority();

    /** InsureDirectory's own sign-in app registration (insure-directory). */
    Optional<String> directoryClientId();

    Optional<String> directoryClientSecret();

    @WithDefault("https://graph.microsoft.com/v1.0")
    String graphUrl();

    @WithDefault("https://graph.microsoft.com/.default")
    String graphScope();

    /**
     * Gives new people with an email address an email sign-in identity, which External ID's sign-in pages need.
     * Off for a workforce tenant, where people sign in with their user principal name.
     */
    @WithDefault("true")
    boolean emailSignIn();
}
