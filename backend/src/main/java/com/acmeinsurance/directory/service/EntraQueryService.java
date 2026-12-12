package com.acmeinsurance.directory.service;

import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.JSON_ATTRIBUTES;
import static com.acmeinsurance.common.Constants.JSON_COUNT;
import static com.acmeinsurance.common.Constants.JSON_DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.JSON_DN;
import static com.acmeinsurance.common.Constants.JSON_ENTRIES;
import static com.acmeinsurance.common.Constants.JSON_FILTER;
import static com.acmeinsurance.common.Constants.JSON_ID;
import static com.acmeinsurance.common.Constants.JSON_MILLIS;
import static com.acmeinsurance.common.Constants.JSON_NAME;
import static com.acmeinsurance.common.Constants.JSON_SIZE_LIMIT;
import static com.acmeinsurance.common.Constants.JSON_TRUNCATED;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.EntraTokens;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.DirectoryConfig;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.db.SavedQueries;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * The developer query page on Microsoft Entra ID (DIRECTORY=entra). The page builds a Microsoft Graph request and
 * the code that sends it; this runs the same request, so a developer sees what the code will return.
 *
 * <p>The backend may read and change every user and group in the tenant, so a request is not passed on as it comes:
 * only the read-only paths below are run, and the query string is taken apart, checked and rebuilt.
 */
@ApplicationScoped
public class EntraQueryService {

    /** Marks this service's rows in the saved_query table, where LDAP queries have their base DN. */
    static final String SAVED_BASE = "entra";

    private static final String GUID = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final String GROUP_CAST = "/microsoft\\.graph\\.group";
    /** People and groups, one person's feature grants and one person's account grants. */
    private static final Pattern PATHS = Pattern.compile("/users|/groups|/users/" + GUID
            + "/(?:appRoleAssignments|memberOf" + GROUP_CAST + ")");
    /** Run once for each result: everything below a granted account. */
    private static final Pattern EACH = Pattern.compile("/groups/\\{id}/transitiveMembers" + GROUP_CAST);
    private static final String ID_PLACEHOLDER = "{id}";

    private static final String FILTER = "$filter";
    private static final Map<String, Pattern> OPTIONS = Map.of(
            FILTER, Pattern.compile("[^\\p{Cntrl}]{1,2000}"),
            "$select", Pattern.compile("\\w+(?:,\\w+){0,60}"),
            "$top", Pattern.compile("[1-9]\\d{0,2}"),
            "$count", Pattern.compile("true"));
    private static final Set<String> WHERE_PROPERTIES = Set.of(GRAPH_APP_ROLE_ID, "resourceId");

    private static final String PATH = "path";
    private static final String WHERE = "where";
    private static final String PROPERTY = "property";
    private static final String IN = "in";
    private static final String EACH_PATH = "each";
    private static final String QUERY = "query";
    private static final String KIND = "kind";
    private static final String ODATA = "@odata";
    private static final String ROLE = "appRole";
    private static final String PRINCIPAL_NAME = "principalDisplayName";
    private static final String UPN = "userPrincipalName";
    private static final String ACTOR_UNKNOWN = "unknown";
    private static final int DEFAULT_SIZE_LIMIT = 100;
    /** Most assignments read to find the ones a where clause keeps (Graph cannot filter them by role). */
    private static final int SCAN_LIMIT = 5000;
    private static final int MAX_SAVED = 4000;

    /** A checked request. */
    private record Request(String path, String property, Set<String> in, String each, String filter) {
    }

    private final GraphClient graph;
    private final EntraTenant tenant;
    private final SavedQueries saved;
    private final ObjectMapper json;
    private final EntraTokens issuer;
    private final int maxResults;

    public EntraQueryService(final GraphClient graph, final EntraTenant tenant, final SavedQueries saved,
                             final ObjectMapper json, final EntraTokens issuer, final DirectoryConfig cfg) {
        this.graph = graph;
        this.tenant = tenant;
        this.saved = saved;
        this.json = json;
        this.issuer = issuer;
        this.maxResults = cfg.query().maxResults();
    }

    /**
     * Body: path (a Graph path with its query), where ({property, in}: keeps only matching items), each (a path run
     * for every result, {id} standing for the result's ID) and sizeLimit.
     */
    Map<String, Object> run(final Map<String, Object> body) {
        final Request q = request(body);
        final int limit = Math.clamp(body.get(JSON_SIZE_LIMIT) instanceof final Number n ? n.intValue()
                : DEFAULT_SIZE_LIMIT, 1, maxResults);
        final long started = System.nanoTime();
        final List<JsonNode> found = new ArrayList<>(graph.list(q.path(), q.in() == null ? limit + 1 : SCAN_LIMIT));
        if (q.in() != null) {
            found.removeIf(i -> !q.in().contains(i.path(q.property()).asText()));
        }
        if (q.each() != null) {
            final Set<String> seen = new HashSet<>();
            found.forEach(i -> seen.add(i.path(GRAPH_ID).asText()));
            for (final JsonNode i : List.copyOf(found)) {
                if (found.size() > limit) {
                    break;
                }
                graph.list(q.each().replace(ID_PLACEHOLDER, i.path(GRAPH_ID).asText()), limit + 1).stream()
                        .filter(below -> seen.add(below.path(GRAPH_ID).asText())).forEach(found::add);
            }
        }
        final List<Map<String, Object>> entries = found.stream().limit(limit).map(this::entry).toList();
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(JSON_FILTER, q.filter());
        out.put(JSON_COUNT, entries.size());
        out.put(JSON_TRUNCATED, found.size() > limit);
        out.put(JSON_SIZE_LIMIT, limit);
        out.put(JSON_MILLIS, (System.nanoTime() - started) / 1_000_000);
        out.put(JSON_ENTRIES, entries);
        return out;
    }

    /** What the page needs to build requests: the features, and the names our attributes have in Entra. */
    Map<String, Object> schema() {
        final List<Map<String, Object>> features = new ArrayList<>();
        tenant.roles().stream().sorted(Comparator.comparing(EntraTenant.Role::value)).forEach(r -> {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put(JSON_ID, r.id());
            m.put("value", r.value());
            m.put(JSON_DISPLAY_NAME, r.displayName());
            features.add(m);
        });
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("apiAppId", tenant.apiAppId());
        out.put("servicePrincipalId", tenant.apiServicePrincipal());
        // For code that checks a token itself
        out.put("issuer", issuer.endpoints().issuer());
        out.put("jwksUri", issuer.endpoints().jwks());
        out.put("features", features);
        out.put("users", properties(EntraTenant.USER_PROPERTIES, EntraTenant.USER_EXTENSIONS));
        out.put("groups", properties(EntraTenant.GROUP_PROPERTIES, EntraTenant.GROUP_EXTENSIONS));
        return out;
    }

    private List<Map<String, String>> properties(final Map<String, String> standard, final List<String> extensions) {
        final List<Map<String, String>> out = new ArrayList<>();
        standard.values().forEach(p -> out.add(Map.of(JSON_NAME, p, PROPERTY, p)));
        extensions.forEach(x -> out.add(Map.of(JSON_NAME, x + " (extension)", PROPERTY, tenant.ext(x))));
        out.sort(Comparator.comparing(m -> m.get(JSON_NAME).toLowerCase(Locale.ROOT)));
        return out;
    }

    /** Body: name and query, the page's own description of the query; it is checked when it is run. */
    SavedQueries.SavedQuery save(final Session session, final Map<String, Object> body) throws SQLException {
        if (body == null || !(body.get(JSON_NAME) instanceof final String name) || name.isBlank()) {
            throw ApiException.badRequest("name is required");
        }
        if (!(body.get(QUERY) instanceof final Map<?, ?> q) || !(q.get(KIND) instanceof final String kind)) {
            throw ApiException.badRequest("missing query");
        }
        final String text;
        try {
            text = json.writeValueAsString(q);
        } catch (final JsonProcessingException _) {
            throw ApiException.badRequest("missing query");
        }
        if (text.length() > MAX_SAVED) {
            throw ApiException.badRequest("the query is too long to save");
        }
        return saved.add(new SavedQueries.SavedQuery(0, name.trim(), null, SAVED_BASE, kind, text, "",
                session == null ? ACTOR_UNKNOWN : session.username(), null));
    }

    // ---- checking ---------------------------------------------------------------

    private Request request(final Map<String, Object> body) {
        if (body == null || !(body.get(PATH) instanceof final String path)) {
            throw ApiException.badRequest("missing path");
        }
        final String holders = "/servicePrincipals/" + tenant.apiServicePrincipal() + "/appRoleAssignedTo";
        final Map<String, String> options = new LinkedHashMap<>();
        final String checked = check(path, p -> PATHS.matcher(p).matches() || p.equals(holders), options);
        String property = null;
        Set<String> in = null;
        if (body.get(WHERE) instanceof final Map<?, ?> where) {
            property = String.valueOf(where.get(PROPERTY));
            if (!WHERE_PROPERTIES.contains(property) || !(where.get(IN) instanceof final List<?> values)) {
                throw ApiException.badRequest("where must name appRoleId or resourceId, and a list of values");
            }
            in = new HashSet<>(values.stream().map(String::valueOf).toList());
        }
        final String each = body.get(EACH_PATH) instanceof final String e
                ? check(e, p -> EACH.matcher(p).matches(), new LinkedHashMap<>()) : null;
        return new Request(checked, property, in, each, options.get(FILTER));
    }

    /** The path as it may be sent: a known path, and known options encoded anew. */
    private static String check(final String given, final Predicate<String> known,
                                final Map<String, String> options) {
        final int q = given.indexOf('?');
        final String path = q < 0 ? given : given.substring(0, q);
        if (!known.test(path)) {
            throw ApiException.badRequest("This request cannot be run here: " + path);
        }
        if (q >= 0) {
            for (final String option : given.substring(q + 1).split("&")) {
                addOption(option, options);
            }
        }
        final StringBuilder out = new StringBuilder(path);
        options.forEach((name, value) -> out.append(out.length() == path.length() ? '?' : '&').append(name).append('=')
                .append(GraphClient.encode(value)));
        return out.toString();
    }

    private static void addOption(final String option, final Map<String, String> options) {
        final int eq = option.indexOf('=');
        final String name = eq < 0 ? option : option.substring(0, eq);
        final String value;
        try {
            value = eq < 0 ? "" : URLDecoder.decode(option.substring(eq + 1), StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException _) {
            throw ApiException.badRequest("badly encoded value for " + name);
        }
        final Pattern allowed = OPTIONS.get(name);
        if (allowed == null || !allowed.matcher(value).matches() || options.put(name, value) != null) {
            throw ApiException.badRequest("not allowed here: " + name);
        }
    }

    // ---- results ----------------------------------------------------------------

    /** A Graph object as the results list shows it: a title and its properties as lists of text. */
    private Map<String, Object> entry(final JsonNode node) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        node.properties().forEach(p -> {
            final List<String> values = values(p.getValue());
            if (!values.isEmpty() && !p.getKey().startsWith(ODATA)) {
                attrs.put(p.getKey(), values);
            }
        });
        String title = null;
        if (node.has(GRAPH_APP_ROLE_ID)) {
            final String id = node.path(GRAPH_APP_ROLE_ID).asText();
            final String role = tenant.roles().stream().filter(r -> r.id().equals(id)).map(EntraTenant.Role::value)
                    .findFirst().orElse(id);
            attrs.put(ROLE, List.of(role));
            title = node.path(PRINCIPAL_NAME).asText("") + " · " + role;
        }
        for (final String name : List.of(JSON_DISPLAY_NAME, UPN, GRAPH_ID)) {
            title = title == null ? node.path(name).asText(null) : title;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(JSON_DN, title);
        out.put(JSON_ATTRIBUTES, attrs);
        return out;
    }

    private static List<String> values(final JsonNode property) {
        final List<String> out = new ArrayList<>();
        (property.isArray() ? property : List.of(property)).forEach(v -> {
            if (!v.isNull()) {
                out.add(v.isValueNode() ? v.asText() : v.toString());
            }
        });
        return out;
    }
}
