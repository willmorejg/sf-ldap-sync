package com.acmeinsurance.common.testsupport;

import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLES;
import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_ERROR_CODE;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.GRAPH_NEXT_LINK;
import static com.acmeinsurance.common.Constants.GRAPH_ODATA_ID;
import static com.acmeinsurance.common.Constants.GRAPH_PRINCIPAL_ID;
import static com.acmeinsurance.common.Constants.GRAPH_RESOURCE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_VALUE;
import static com.acmeinsurance.common.Constants.HEADER_AUTHORIZATION;
import static com.acmeinsurance.common.Constants.HEADER_CONTENT_TYPE;
import static com.acmeinsurance.common.Constants.HEADER_RETRY_AFTER;
import static com.acmeinsurance.common.Constants.JSON_ERROR;
import static com.acmeinsurance.common.Constants.JSON_MESSAGE;
import static com.acmeinsurance.common.Constants.MEDIA_TYPE_JSON;
import static com.acmeinsurance.common.Constants.OIDC_AUTHORIZATION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_DISCOVERY;
import static com.acmeinsurance.common.Constants.OIDC_END_SESSION_ENDPOINT;
import static com.acmeinsurance.common.Constants.OIDC_ISSUER;
import static com.acmeinsurance.common.Constants.OIDC_JWKS_URI;
import static com.acmeinsurance.common.Constants.OIDC_TOKEN_ENDPOINT;
import static com.acmeinsurance.common.Constants.PARAM_ACCESS_TOKEN;
import static com.acmeinsurance.common.Constants.PARAM_CLIENT_SECRET;
import static com.acmeinsurance.common.Constants.PARAM_EXPIRES_IN;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.lang.JoseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in for Microsoft Graph and the Entra token endpoint, for tests: users, groups, group membership, app role
 * assignments, and one application (acme-insurance-api) with its app roles and service principal, all in memory.
 * It answers the requests the Entra store and the Graph client make: $filter with eq and and, $top paging with
 * nextLink, PATCH with null removing a property. $select is ignored (everything is returned).
 */
public final class FakeGraph implements AutoCloseable {

    public static final String TENANT = "tenant-1";
    public static final String CLIENT_ID = "backend-client";
    public static final String CLIENT_SECRET = "test-only-graph-secret";
    public static final String API_APP_ID = "11111111-2222-3333-4444-555555555555";
    public static final String DOMAIN = "acmetest.onmicrosoft.com";
    /** InsureDirectory's sign-in app (insure-directory), for the code and refresh grants. */
    public static final String SIGN_IN_CLIENT_ID = "directory-client";
    public static final String SIGN_IN_CLIENT_SECRET = "test-only-sign-in-secret";
    private static final String UPN = "userPrincipalName";
    private static final String VERSION = "/v1.0";
    private static final String TOKEN = "fake-graph-token";
    private static final Pattern EQ = Pattern.compile("(\\S+) eq '((?:[^']|'')*)'");
    private static final Pattern ID = Pattern.compile("[^/?]+");

    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    private Map<String, ObjectNode> users = new LinkedHashMap<>();
    private final Map<String, ObjectNode> groups = new LinkedHashMap<>();
    /** group ID to the IDs of its members (users and groups). */
    private Map<String, Set<String>> members = new HashMap<>();
    private Map<String, ObjectNode> assignments = new LinkedHashMap<>();
    private final ArrayNode appRoles = json.createArrayNode();
    private final String servicePrincipal = UUID.randomUUID().toString();
    private final AtomicInteger tokens = new AtomicInteger();
    private final AtomicInteger throttle = new AtomicInteger();
    /** Replication delay: reads by ID left before a new object shows, and stale copies after a change. */
    private final AtomicInteger lag = new AtomicInteger();
    /** Sign-in: the key that signs access tokens, codes waiting to be redeemed, and refresh tokens. */
    private final RsaJsonWebKey key;
    private final Map<String, Map<String, Object>> codes = new HashMap<>();
    private final Map<String, Map<String, Object>> refreshes = new HashMap<>();
    private final Map<String, Integer> hidden = new HashMap<>();
    private final Set<String> unindexed = new LinkedHashSet<>();
    private boolean searchLags;
    /** Refusals left for deletes of a grant: Graph answers 404 while it is new, and the grant stays. */
    private final AtomicInteger refusedRevokes = new AtomicInteger();
    /** While set, what reads of users, their memberships and their app roles still show. */
    private Frozen frozen;
    private final AtomicInteger writes = new AtomicInteger();
    private final Map<String, ObjectNode> stale = new HashMap<>();
    private final Map<String, Integer> staleReads = new HashMap<>();

    private record Frozen(Map<String, ObjectNode> users, Map<String, Set<String>> members,
                          Map<String, ObjectNode> assignments) {
    }

    public FakeGraph() {
        try {
            key = RsaJwkGenerator.generateJwk(2048);
            key.setKeyId("fake-key");
        } catch (final JoseException e) {
            throw new IllegalStateException(e);
        }
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    public String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public String graphUrl() {
        return base() + VERSION;
    }

    public String tokenUrl() {
        return base() + "/" + TENANT + "/oauth2/v2.0/token";
    }

    /** The issuer of the access tokens, as External ID's: {authority}/v2.0. */
    public String issuer() {
        return base() + "/" + TENANT + "/v2.0";
    }

    /**
     * A code the token endpoint redeems once, for an access token for acme-insurance-api with these claims (the
     * audience can be overridden with "aud", to test a token for something else).
     */
    public synchronized String issueCode(final Map<String, Object> claims) {
        final String code = UUID.randomUUID().toString();
        codes.put(code, new HashMap<>(claims));
        return code;
    }

    /** Adds an app role to acme-insurance-api and returns its ID. */
    public synchronized String role(final String value, final String displayName) {
        final String id = UUID.randomUUID().toString();
        appRoles.addObject().put(GRAPH_ID, id).put(GRAPH_VALUE, value).put("displayName", displayName)
                .put("isEnabled", true);
        return id;
    }

    /** Puts a user as is (for example one a sync owns) and returns its ID. */
    public synchronized String putUser(final Map<String, Object> fields) {
        final ObjectNode u = json.valueToTree(fields);
        final String id = UUID.randomUUID().toString();
        u.put(GRAPH_ID, id).put("accountEnabled", true);
        users.put(id, u);
        return id;
    }

    /** Puts a group as is (for example a client made by hand) and returns its ID. */
    public synchronized String putGroup(final Map<String, Object> fields) {
        final ObjectNode g = json.valueToTree(fields);
        final String id = UUID.randomUUID().toString();
        g.put(GRAPH_ID, id);
        groups.put(id, g);
        return id;
    }

    public synchronized void putMember(final String groupId, final String memberId) {
        members.computeIfAbsent(groupId, k -> new LinkedHashSet<>()).add(memberId);
    }

    /** The only group, or user, whose property has this value; null when there is none. */
    public synchronized JsonNode groupWith(final String property, final String value) {
        return with(groups, property, value);
    }

    public synchronized JsonNode userWith(final String property, final String value) {
        return with(users, property, value);
    }

    private static JsonNode with(final Map<String, ObjectNode> store, final String property, final String value) {
        final List<ObjectNode> found = store.values().stream().filter(o -> value.equals(o.path(property).asText()))
                .toList();
        if (found.size() > 1) {
            throw new IllegalStateException(found.size() + " objects have " + property + " = " + value);
        }
        return found.isEmpty() ? null : found.getFirst();
    }

    public synchronized int userCount() {
        return users.size();
    }

    public synchronized int groupCount() {
        return groups.size();
    }

    /** Writes (POST, PATCH, DELETE) sent to Graph so far. */
    public int writes() {
        return writes.get();
    }

    /** While on, searches do not show objects made since: Graph's index lags behind reads by ID. */
    public synchronized void searchLags(final boolean on) {
        unindexed.clear();
        searchLags = on;
    }

    /** The next n deletes of a membership or an app role assignment answer 404, as for a grant seconds old. */
    public void refuseRevokes(final int n) {
        refusedRevokes.set(n);
    }

    /** The next n reads of this object by ID answer 404, as a replica that has not seen it yet. */
    public synchronized void hide(final String id, final int n) {
        hidden.put(id, n);
    }

    /** While on, every read of users, their memberships and their app roles answers as things are now. */
    public synchronized void freezeUserReads(final boolean on) {
        if (!on) {
            frozen = null;
            return;
        }
        final Map<String, Set<String>> m = new HashMap<>();
        members.forEach((k, v) -> m.put(k, new LinkedHashSet<>(v)));
        frozen = new Frozen(copy(users), m, copy(assignments));
    }

    private static Map<String, ObjectNode> copy(final Map<String, ObjectNode> store) {
        final Map<String, ObjectNode> out = new LinkedHashMap<>();
        store.forEach((k, v) -> out.put(k, v.deepCopy()));
        return out;
    }

    public synchronized JsonNode user(final String id) {
        return users.get(id);
    }

    public synchronized JsonNode group(final String id) {
        return groups.get(id);
    }

    public synchronized Set<String> membersOf(final String groupId) {
        return Set.copyOf(members.getOrDefault(groupId, Set.of()));
    }

    public synchronized Set<String> rolesOf(final String userId) {
        final Set<String> out = new LinkedHashSet<>();
        assignments.values().stream().filter(a -> userId.equals(a.path(GRAPH_PRINCIPAL_ID).asText()))
                .forEach(a -> out.add(a.path(GRAPH_APP_ROLE_ID).asText()));
        return out;
    }

    /** How many tokens were handed out. */
    public int tokens() {
        return tokens.get();
    }

    /** Answers the next n Graph requests with 429 and Retry-After: 0. */
    public void throttle(final int n) {
        throttle.set(n);
    }

    /**
     * Imitates Graph's replication delay from now on: a new user or group is not found for its first n reads by ID
     * (of itself, its members or its memberships), and a changed one reads as it was for the next n reads.
     */
    public void lag(final int n) {
        lag.set(n);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ---- dispatch ---------------------------------------------------------------

    private synchronized void handle(final HttpExchange x) throws IOException {
        try (x) {
            final String path = x.getRequestURI().getRawPath();
            final Map<String, String> query = query(x.getRequestURI().getRawQuery());
            final String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (path.endsWith("/oauth2/v2.0/token")) {
                final String grant = query(body).getOrDefault("grant_type", "");
                if ("client_credentials".equals(grant)) {
                    token(x, body);
                } else {
                    signIn(x, query(body));
                }
                return;
            }
            if (path.equals("/" + TENANT + OIDC_DISCOVERY)) {
                final String authority = base() + "/" + TENANT;
                send(x, 200, json.createObjectNode().put(OIDC_ISSUER, issuer())
                        .put(OIDC_AUTHORIZATION_ENDPOINT, authority + "/oauth2/v2.0/authorize")
                        .put(OIDC_TOKEN_ENDPOINT, authority + "/oauth2/v2.0/token")
                        .put(OIDC_JWKS_URI, authority + "/discovery/v2.0/keys")
                        .put(OIDC_END_SESSION_ENDPOINT, authority + "/oauth2/v2.0/logout"));
                return;
            }
            if (path.endsWith("/discovery/v2.0/keys")) {
                send(x, 200, json.readTree(new JsonWebKeySet(key).toJson()));
                return;
            }
            if (!("Bearer " + TOKEN).equals(x.getRequestHeaders().getFirst(HEADER_AUTHORIZATION))) {
                error(x, 401, "InvalidAuthenticationToken", "no token");
                return;
            }
            if (throttle.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                x.getResponseHeaders().add(HEADER_RETRY_AFTER, "0");
                error(x, 429, "TooManyRequests", "slow down");
                return;
            }
            if (!"GET".equals(x.getRequestMethod())) {
                writes.incrementAndGet();
            }
            route(x, x.getRequestMethod(), path.substring(VERSION.length()), query,
                    body.isBlank() ? null : (ObjectNode) json.readTree(body));
        }
    }

    private void route(final HttpExchange x, final String method, final String path, final Map<String, String> q,
                       final ObjectNode body) throws IOException {
        final String[] p = path.substring(1).split("/");
        final String root = p[0];
        if ("applications".equals(root)) {
            final ObjectNode app = json.createObjectNode();
            app.set(GRAPH_APP_ROLES, appRoles);
            final boolean match = q.getOrDefault("$filter", "").contains(API_APP_ID);
            send(x, 200, page(match ? List.of(app) : List.of(), q, path));
        } else if ("servicePrincipals".equals(root)) {
            final boolean match = q.getOrDefault("$filter", "").contains(API_APP_ID);
            send(x, 200, page(match ? List.of(json.createObjectNode().put(GRAPH_ID, servicePrincipal)) : List.of(),
                    q, path));
        } else if ("users".equals(root) && "GET".equals(method) && frozen != null) {
            final Frozen now = new Frozen(users, members, assignments);
            show(frozen);
            try {
                objects(x, method, users, p, q, body, path);
            } finally {
                show(now);
            }
        } else if ("users".equals(root) || "groups".equals(root)) {
            objects(x, method, "users".equals(root) ? users : groups, p, q, body, path);
        } else {
            error(x, 404, "Request_ResourceNotFound", path);
        }
    }

    private void show(final Frozen f) {
        users = f.users();
        members = f.members();
        assignments = f.assignments();
    }

    private void objects(final HttpExchange x, final String method, final Map<String, ObjectNode> store,
                         final String[] p, final Map<String, String> q, final ObjectNode body, final String path)
            throws IOException {
        if (p.length == 1) {
            if ("POST".equals(method)) {
                if (emailTaken(x, null, body) || nameTaken(x, body)) {
                    return;
                }
                final String id = UUID.randomUUID().toString();
                body.put(GRAPH_ID, id).put("createdDateTime", Instant.now().toString());
                if (store == users) {
                    body.put("accountEnabled", body.path("accountEnabled").asBoolean(true));
                }
                store.put(id, body);
                if (searchLags) {
                    unindexed.add(id);
                }
                if (lag.get() > 0) {
                    hidden.put(id, lag.get());
                }
                send(x, 201, body);
            } else {
                send(x, 200, page(filter(store.values(), q.get("$filter")).stream()
                        .filter(o -> !unindexed.contains(o.path(GRAPH_ID).asText())).toList(), q, path));
            }
            return;
        }
        final String id = store == users ? userId(p[1]) : p[1];
        final ObjectNode o = store.get(id);
        if (o == null || !ID.matcher(id).matches()) {
            error(x, 404, "Request_ResourceNotFound", "Resource '" + id + "' does not exist");
            return;
        }
        if ("GET".equals(method) && delayed(x, id, p.length == 2)) {
            return;
        }
        if (p.length == 2) {
            if ("PATCH".equals(method) && emailTaken(x, id, body)) {
                return;
            }
            if ("PATCH".equals(method) && lag.get() > 0) {
                stale.put(id, o.deepCopy());
                staleReads.put(id, lag.get());
            }
            single(x, method, store, id, o, body);
        } else {
            related(x, method, id, p, q, body, path);
        }
    }

    /** A user can be named by ID or by sign-in name (userPrincipalName). */
    private String userId(final String idOrName) {
        final String name = URLDecoder.decode(idOrName, StandardCharsets.UTF_8);
        return users.values().stream().filter(u -> name.equalsIgnoreCase(u.path(UPN).asText()))
                .map(u -> u.path(GRAPH_ID).asText()).findFirst().orElse(idOrName);
    }

    /** Refuses, as Entra does, a second user with the same sign-in name. */
    private boolean nameTaken(final HttpExchange x, final ObjectNode body) throws IOException {
        final String name = body.path(UPN).asText("");
        if (name.isEmpty() || users.values().stream().noneMatch(u -> name.equalsIgnoreCase(u.path(UPN).asText()))) {
            return false;
        }
        error(x, 400, "Request_BadRequest",
                "Another object with the same value for property userPrincipalName already exists.");
        return true;
    }

    /** Refuses, as Entra does, a sign-in address that another user has. */
    private boolean emailTaken(final HttpExchange x, final String self, final ObjectNode body) throws IOException {
        for (final JsonNode wanted : body.path("identities")) {
            for (final ObjectNode u : users.values()) {
                for (final JsonNode has : u.path("identities")) {
                    if (!u.path(GRAPH_ID).asText().equals(self) && "emailAddress".equals(wanted.path("signInType")
                            .asText()) && has.path("issuerAssignedId").asText().equalsIgnoreCase(wanted.path(
                                    "issuerAssignedId").asText())) {
                        error(x, 400, "Request_BadRequest",
                                "Another object with the same value for property proxyAddresses already exists.");
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Answers a read the way a lagging replica would; false when the read should go ahead. */
    private boolean delayed(final HttpExchange x, final String id, final boolean itself) throws IOException {
        if (hidden.getOrDefault(id, 0) > 0) {
            hidden.merge(id, -1, Integer::sum);
            error(x, 404, "Request_ResourceNotFound", "Resource '" + id + "' does not exist");
            return true;
        }
        if (itself && staleReads.getOrDefault(id, 0) > 0) {
            staleReads.merge(id, -1, Integer::sum);
            send(x, 200, stale.get(id));
            return true;
        }
        return false;
    }

    private void single(final HttpExchange x, final String method, final Map<String, ObjectNode> store,
                        final String id, final ObjectNode o, final ObjectNode body) throws IOException {
        switch (method) {
            case "GET" -> send(x, 200, o);
            case "PATCH" -> {
                for (final Iterator<Map.Entry<String, JsonNode>> it = body.properties().iterator(); it.hasNext(); ) {
                    final Map.Entry<String, JsonNode> f = it.next();
                    if (f.getValue().isNull()) {
                        o.remove(f.getKey());
                    } else {
                        o.set(f.getKey(), f.getValue());
                    }
                }
                send(x, 204, null);
            }
            case "DELETE" -> {
                store.remove(id);
                members.remove(id);
                members.values().forEach(m -> m.remove(id));
                assignments.values().removeIf(a -> id.equals(a.path(GRAPH_PRINCIPAL_ID).asText()));
                send(x, 204, null);
            }
            default -> error(x, 405, "MethodNotAllowed", method);
        }
    }

    private void related(final HttpExchange x, final String method, final String id, final String[] p,
                         final Map<String, String> q, final ObjectNode body, final String path) throws IOException {
        final String rel = p[2];
        if ("DELETE".equals(method) && refusedRevokes.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            error(x, 404, "Request_ResourceNotFound", "Resource '" + p[3] + "' does not exist");
            return;
        }
        if ("memberOf".equals(rel)) {
            final List<ObjectNode> of = new ArrayList<>();
            members.forEach((g, m) -> {
                if (m.contains(id) && groups.containsKey(g)) {
                    of.add(groups.get(g));
                }
            });
            send(x, 200, page(of, q, path));
        } else if ("transitiveMembers".equals(rel)) {
            final List<ObjectNode> below = new ArrayList<>();
            below(id, below);
            send(x, 200, page(below, q, path));
        } else if ("members".equals(rel) && "GET".equals(method)) {
            final boolean groupsOnly = p.length > 3; // .../members/microsoft.graph.group
            send(x, 200, page(members.getOrDefault(id, Set.of()).stream()
                    .filter(m -> groups.containsKey(m) || !groupsOnly && users.containsKey(m))
                    .map(m -> groups.containsKey(m) ? groups.get(m) : users.get(m)).toList(), q, path));
        } else if ("members".equals(rel) && "POST".equals(method)) {
            final String ref = body.path(GRAPH_ODATA_ID).asText();
            final String member = ref.substring(ref.lastIndexOf('/') + 1);
            if (hidden.getOrDefault(member, 0) > 0) {
                // Graph refuses to reference an object not yet on every replica.
                hidden.merge(member, -1, Integer::sum);
                error(x, 404, "Request_ResourceNotFound", "Resource '" + member + "' does not exist");
                return;
            }
            if (!members.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(member)) {
                error(x, 400, "Request_BadRequest", "One or more added object references already exist");
                return;
            }
            send(x, 204, null);
        } else if ("members".equals(rel) && "DELETE".equals(method)) {
            if (!members.getOrDefault(id, new LinkedHashSet<>()).remove(p[3])) {
                error(x, 400, "Request_BadRequest", "The source resource object or one of the objects being referenced"
                        + " do not exist.");
                return;
            }
            send(x, 204, null);
        } else if ("appRoleAssignments".equals(rel)) {
            assignmentsOf(x, method, id, p, q, body, path);
        } else {
            error(x, 404, "Request_ResourceNotFound", path);
        }
    }

    /** The groups below a group, however deep. */
    private void below(final String id, final List<ObjectNode> out) {
        for (final String m : members.getOrDefault(id, Set.of())) {
            if (groups.containsKey(m)) {
                out.add(groups.get(m));
                below(m, out);
            }
        }
    }

    private void assignmentsOf(final HttpExchange x, final String method, final String id, final String[] p,
                               final Map<String, String> q, final ObjectNode body, final String path)
            throws IOException {
        switch (method) {
            case "GET" -> send(x, 200, page(assignments.values().stream()
                    .filter(a -> id.equals(a.path(GRAPH_PRINCIPAL_ID).asText())).toList(), q, path));
            case "POST" -> {
                final boolean known = appRoles.valueStream()
                        .anyMatch(r -> r.path(GRAPH_ID).asText().equals(body.path(GRAPH_APP_ROLE_ID).asText()));
                if (!known || !servicePrincipal.equals(body.path(GRAPH_RESOURCE_ID).asText())) {
                    error(x, 400, "Request_BadRequest", "no such app role");
                    return;
                }
                if (rolesOf(id).contains(body.path(GRAPH_APP_ROLE_ID).asText())) {
                    error(x, 409, "Request_MultipleObjectsWithSameKeyValue", "EntitlementGrant entry already exists.");
                    return;
                }
                final String aid = UUID.randomUUID().toString();
                body.put(GRAPH_ID, aid);
                assignments.put(aid, body);
                send(x, 201, body);
            }
            case "DELETE" -> {
                assignments.remove(p[3]);
                send(x, 204, null);
            }
            default -> error(x, 405, "MethodNotAllowed", method);
        }
    }

    // ---- helpers ----------------------------------------------------------------

    private void token(final HttpExchange x, final String body) throws IOException {
        if (!query(body).getOrDefault(PARAM_CLIENT_SECRET, "").equals(CLIENT_SECRET)) {
            final ObjectNode e = json.createObjectNode().put(JSON_ERROR, "invalid_client")
                    .put("error_description", "bad secret");
            send(x, 401, e);
            return;
        }
        tokens.incrementAndGet();
        send(x, 200, json.createObjectNode().put(PARAM_ACCESS_TOKEN, TOKEN).put(PARAM_EXPIRES_IN, 3600));
    }

    /** The code and refresh grants of the sign-in app: an RS256 access token for acme-insurance-api. */
    private void signIn(final HttpExchange x, final Map<String, String> form) throws IOException {
        if (!SIGN_IN_CLIENT_ID.equals(form.get("client_id"))
                || !SIGN_IN_CLIENT_SECRET.equals(form.get("client_secret"))) {
            send(x, 401, json.createObjectNode().put(JSON_ERROR, "invalid_client"));
            return;
        }
        final Map<String, Object> claims = "refresh_token".equals(form.get("grant_type"))
                ? refreshes.remove(form.getOrDefault("refresh_token", ""))
                : codes.remove(form.getOrDefault("code", ""));
        if (claims == null) {
            send(x, 400, json.createObjectNode().put(JSON_ERROR, "invalid_grant"));
            return;
        }
        final JwtClaims c = new JwtClaims();
        c.setIssuer(issuer());
        c.setAudience(String.valueOf(claims.getOrDefault("aud", API_APP_ID)));
        c.setSubject(UUID.randomUUID().toString());
        c.setIssuedAtToNow();
        c.setExpirationTimeMinutesInTheFuture(60);
        claims.forEach((k, v) -> {
            if (!"aud".equals(k)) {
                c.setClaim(k, v);
            }
        });
        final JsonWebSignature jws = new JsonWebSignature();
        jws.setPayload(c.toJson());
        jws.setKey(key.getPrivateKey());
        jws.setKeyIdHeaderValue(key.getKeyId());
        jws.setAlgorithmHeaderValue(AlgorithmIdentifiers.RSA_USING_SHA256);
        final String refresh = UUID.randomUUID().toString();
        refreshes.put(refresh, claims);
        try {
            send(x, 200, json.createObjectNode().put(PARAM_ACCESS_TOKEN, jws.getCompactSerialization())
                    .put("refresh_token", refresh).put(PARAM_EXPIRES_IN, 3600).put("token_type", "Bearer"));
        } catch (final JoseException e) {
            throw new IOException(e);
        }
    }

    private static List<ObjectNode> filter(final Iterable<ObjectNode> all, final String filter) {
        final List<ObjectNode> out = new ArrayList<>();
        for (final ObjectNode o : all) {
            boolean ok = true;
            if (filter != null) {
                for (final String clause : filter.split(" and ")) {
                    final Matcher m = EQ.matcher(clause.trim());
                    ok &= m.matches() && m.group(2).replace("''", "'").equalsIgnoreCase(o.path(m.group(1)).asText());
                }
            }
            if (ok) {
                out.add(o);
            }
        }
        return out;
    }

    /** A page of $top items (100 without it), with a nextLink carrying $skip when there are more. */
    private ObjectNode page(final List<? extends JsonNode> items, final Map<String, String> q, final String path) {
        final int top = Math.min(Integer.parseInt(q.getOrDefault("$top", "100")), 100);
        final int skip = Integer.parseInt(q.getOrDefault("$skip", "0"));
        final ObjectNode out = json.createObjectNode();
        final ArrayNode value = out.putArray(GRAPH_VALUE);
        items.stream().skip(skip).limit(top).forEach(value::add);
        if (skip + top < items.size()) {
            final StringBuilder next = new StringBuilder(graphUrl() + path + "?$skip=" + (skip + top) + "&$top=" + top);
            if (q.containsKey("$filter")) {
                next.append("&$filter=").append(URLEncoder.encode(q.get("$filter"), StandardCharsets.UTF_8));
            }
            out.put(GRAPH_NEXT_LINK, next.toString());
        }
        return out;
    }

    /** A query string's parameters, decoded. */
    private static Map<String, String> query(final String raw) {
        final Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return m;
        }
        for (final String pair : raw.split("&")) {
            final int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private void error(final HttpExchange x, final int status, final String code, final String message)
            throws IOException {
        final ObjectNode e = json.createObjectNode();
        e.putObject(JSON_ERROR).put(GRAPH_ERROR_CODE, code).put(JSON_MESSAGE, message);
        send(x, status, e);
    }

    private void send(final HttpExchange x, final int status, final JsonNode body) throws IOException {
        if (body == null) {
            x.sendResponseHeaders(status, -1);
            return;
        }
        final byte[] b = json.writeValueAsBytes(body);
        x.getResponseHeaders().add(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON);
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
    }
}
