package com.acmeinsurance.common.graph;

import static com.acmeinsurance.common.Constants.ACME_ADDRESS_LINE2;
import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_POLICY_NUMBER;
import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_UNDERWRITING_COMPANY_DN;
import static com.acmeinsurance.common.Constants.ACME_USER_TYPE;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.DEPARTMENT_NUMBER;
import static com.acmeinsurance.common.Constants.DESCRIPTION;
import static com.acmeinsurance.common.Constants.DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.EMPLOYEE_NUMBER;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.GIVEN_NAME;
import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLES;
import static com.acmeinsurance.common.Constants.GRAPH_EXTENSION_PREFIX;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.GRAPH_VALUE;
import static com.acmeinsurance.common.Constants.L;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.MOBILE;
import static com.acmeinsurance.common.Constants.POSTAL_CODE;
import static com.acmeinsurance.common.Constants.SN;
import static com.acmeinsurance.common.Constants.ST;
import static com.acmeinsurance.common.Constants.STREET;
import static com.acmeinsurance.common.Constants.TITLE;
import static com.acmeinsurance.common.Constants.UID;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * What entra/setup.sh made in the tenant, for the code that reads it (InsureDirectory's entry store and query
 * page, and the sync): the names our attributes have in Entra, and acme-insurance-api's app roles, which are the
 * features.
 */
@ApplicationScoped
public class EntraTenant {

    /** One app role: value feature.permission, or the feature alone (permission null). */
    public record Role(String id, String value, String feature, String permission, String displayName,
                String description) {
    }

    /** Graph's names, the same on users, groups and app roles. */
    private static final String DISPLAY_NAME_PROPERTY = "displayName";
    private static final String DESCRIPTION_PROPERTY = "description";

    /** LDAP attribute to Graph user property; telephoneNumber is businessPhones, a list. */
    public static final Map<String, String> USER_PROPERTIES = Map.ofEntries(
            Map.entry(GIVEN_NAME, "givenName"), Map.entry(SN, "surname"), Map.entry(CN, DISPLAY_NAME_PROPERTY),
            Map.entry(MAIL, "mail"), Map.entry(MOBILE, "mobilePhone"), Map.entry(STREET, "streetAddress"),
            Map.entry(L, "city"), Map.entry(ST, "state"), Map.entry(POSTAL_CODE, "postalCode"),
            Map.entry(TITLE, "jobTitle"), Map.entry(EMPLOYEE_NUMBER, "employeeId"),
            Map.entry(DEPARTMENT_NUMBER, "department"));
    /** LDAP attributes kept as directory extensions on users (acmePolicyNumber holds several values). */
    public static final List<String> USER_EXTENSIONS = List.of(UID, DISPLAY_NAME, ACME_ADDRESS_LINE2,
            ACME_POLICY_NUMBER, ACME_SALESFORCE_ID, ACME_SOURCE, ACME_USER_TYPE, ACME_DEACTIVATED);
    public static final Map<String, String> GROUP_PROPERTIES =
            Map.of(DISPLAY_NAME, DISPLAY_NAME_PROPERTY, DESCRIPTION, DESCRIPTION_PROPERTY);
    public static final List<String> GROUP_EXTENSIONS =
            List.of(CN, EXT_ACCOUNT_LEVEL, ACME_SALESFORCE_ID, ACME_SOURCE, ACME_UNDERWRITING_COMPANY_DN);

    private static final String PERMISSION_SEPARATOR = ".";
    private static final String IS_ENABLED = "isEnabled";

    private final GraphClient graph;
    private final EntraConfig entra;
    private final AtomicReference<List<Role>> roles = new AtomicReference<>();
    private final AtomicReference<String> servicePrincipal = new AtomicReference<>();

    public EntraTenant(final GraphClient graph, final EntraConfig entra) {
        this.graph = graph;
        this.entra = entra;
    }

    /** acme-insurance-api's application ID: it owns the extensions and the app roles. */
    public String apiAppId() {
        return entra.apiAppId().orElseThrow(() -> new IllegalStateException(
                "entra.api-app-id (ENTRA_API_APP_ID) is not set: run entra/setup.sh"));
    }

    /** A directory extension's full name: extension_{application ID without hyphens}_{name}. */
    public String ext(final String name) {
        return GRAPH_EXTENSION_PREFIX + apiAppId().replace("-", "") + "_" + name;
    }

    /** The app roles, read once: entra/setup.sh changes them, then the backend is restarted. */
    public List<Role> roles() {
        List<Role> r = roles.get();
        if (r == null) {
            final List<Role> out = new ArrayList<>();
            for (final JsonNode app : byAppId("/applications", GRAPH_APP_ROLES)) {
                for (final JsonNode role : app.path(GRAPH_APP_ROLES)) {
                    if (role.path(IS_ENABLED).asBoolean(true)) {
                        out.add(role(role));
                    }
                }
            }
            r = List.copyOf(out);
            roles.set(r);
        }
        return r;
    }

    /** The object ID of acme-insurance-api in this tenant: app role assignments name it as their resource. */
    public String apiServicePrincipal() {
        String id = servicePrincipal.get();
        if (id == null) {
            id = byAppId("/servicePrincipals", GRAPH_ID).path(0).path(GRAPH_ID).asText(null);
            if (id == null) {
                throw new IllegalStateException("acme-insurance-api has no service principal: run entra/setup.sh");
            }
            servicePrincipal.set(id);
        }
        return id;
    }

    /** The roles a feature stands for: all of its permissions, or just the one named (which may be null). */
    public List<Role> roles(final String feature, final String permission) {
        return roles().stream().filter(r -> r.feature().equals(feature)
                && (permission == null || permission.equals(r.permission()))).toList();
    }

    private JsonNode byAppId(final String collection, final String select) {
        return graph.get(collection + "?$filter=" + GraphClient.encode("appId eq " + GraphClient.literal(apiAppId()))
                + "&$select=" + select).path(GRAPH_VALUE);
    }

    private static Role role(final JsonNode r) {
        final String value = r.path(GRAPH_VALUE).asText();
        final int dot = value.indexOf(PERMISSION_SEPARATOR);
        return new Role(r.path(GRAPH_ID).asText(), value, dot < 0 ? value : value.substring(0, dot),
                dot < 0 ? null : value.substring(dot + 1), r.path(DISPLAY_NAME_PROPERTY).asText(null),
                r.path(DESCRIPTION_PROPERTY).asText(null));
    }
}
