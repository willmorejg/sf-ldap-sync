package com.acmeinsurance.common.graph;

import static com.acmeinsurance.common.Constants.ACME_POLICY_NUMBER;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_USER_TYPE;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.GRAPH_ACCOUNT_ENABLED;
import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.GRAPH_ODATA_ID;
import static com.acmeinsurance.common.Constants.GRAPH_PRINCIPAL_ID;
import static com.acmeinsurance.common.Constants.GRAPH_RESOURCE_ID;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.TELEPHONE_NUMBER;
import static com.acmeinsurance.common.Constants.UID;
import static com.acmeinsurance.common.graph.EntraTenant.GROUP_EXTENSIONS;
import static com.acmeinsurance.common.graph.EntraTenant.GROUP_PROPERTIES;
import static com.acmeinsurance.common.graph.EntraTenant.USER_EXTENSIONS;
import static com.acmeinsurance.common.graph.EntraTenant.USER_PROPERTIES;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.acmeinsurance.common.web.ApiException;
import com.fasterxml.jackson.databind.JsonNode;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Our people and accounts as Graph users and groups: what InsureDirectory's entry store and the sync share. It reads
 * and builds them in LDAP attribute names (docs/entra.md has the mapping), and takes care of Graph being eventually
 * consistent: for a few seconds after a write, a read or a reference can reach a replica that has not seen it.
 */
@ApplicationScoped
public class EntraObjects {

    /** Most objects read to answer one request of a person's; the sync reads everything. */
    public static final int SCAN_LIMIT = 5000;
    public static final String USERS = "/users";
    public static final String GROUPS = "/groups";
    public static final String MEMBER_OF_GROUPS = "/memberOf/microsoft.graph.group";
    public static final String MEMBER_GROUPS = "/members/microsoft.graph.group";
    public static final String APP_ROLE_ASSIGNMENTS = "/appRoleAssignments";
    public static final String SELECT = "$select=";
    public static final String EQ = " eq ";
    public static final String AND = " and ";
    public static final String UPN = "userPrincipalName";
    public static final String MAIL_NICKNAME = "mailNickname";
    public static final String IDENTITIES = "identities";
    public static final String GRAPH_DISPLAY_NAME = "displayName";
    public static final String GRAPH_DESCRIPTION = "description";
    /** Read-after-write: up to 10 reads, 150 ms apart at first, then up to 1 s apart (about 7 s in all). */
    public static final int SETTLE_ATTEMPTS = 10;

    private static final long SETTLE_PAUSE_MS = 150;
    private static final long SETTLE_MAX_PAUSE_MS = 1000;
    /** Writes that name a new object: about 20 s, on top of the Graph client's own retries. */
    private static final int WRITE_SETTLE_ATTEMPTS = 18;
    private static final Pattern NOT_NICKNAME = Pattern.compile("[^A-Za-z0-9._-]");
    private static final String MEMBERS = "/members";
    private static final String REF = "/$ref";
    private static final String DIRECTORY_OBJECTS = "/directoryObjects/";
    private static final String FILTER = "?$filter=";
    private static final String TOP = "&$top=999";
    private static final String PASSWORD_PROFILE = "passwordProfile";
    private static final String PASSWORD = "password";
    private static final String FORCE_CHANGE = "forceChangePasswordNextSignIn";
    private static final String SIGN_IN_TYPE = "signInType";
    private static final String EMAIL_ADDRESS = "emailAddress";
    /** Named in Graph's refusal of an email address that another user has. */
    private static final String PROXY_ADDRESSES = "proxyAddresses";
    /** In Graph's refusals to add what is there already, and to take away (or name) what is not there. */
    private static final String ALREADY_EXIST = "already exist";
    private static final String NOT_EXIST = "not exist";
    private static final String ISSUER = "issuer";
    private static final String ISSUER_ASSIGNED_ID = "issuerAssignedId";
    private static final String BUSINESS_PHONES = "businessPhones";
    private static final String OTHER_MAILS = "otherMails";
    private static final String CREATED_DATE_TIME = "createdDateTime";
    private static final String PASSWORD_CHANGED = "lastPasswordChangeDateTime";
    private static final String MAIL_ENABLED = "mailEnabled";
    private static final String SECURITY_ENABLED = "securityEnabled";
    private static final String GROUP_NICKNAME_PREFIX = "acct-";
    /** Upper case, lower case, a digit and a symbol, whatever the random part holds. */
    private static final String PASSWORD_PREFIX = "aA1-";
    private static final int PASSWORD_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GraphClient graph;
    private final EntraConfig entra;
    private final EntraTenant tenant;

    public EntraObjects(final GraphClient graph, final EntraConfig entra, final EntraTenant tenant) {
        this.graph = graph;
        this.entra = entra;
        this.tenant = tenant;
    }

    // ---- reading ----------------------------------------------------------------

    public List<JsonNode> findUsers(final String filter, final int max) {
        return graph.list(USERS + FILTER + GraphClient.encode(filter) + "&" + SELECT + userSelect() + TOP, max);
    }

    public List<JsonNode> findGroups(final String filter, final int max) {
        return graph.list(GROUPS + FILTER + GraphClient.encode(filter) + "&" + SELECT + groupSelect() + TOP, max);
    }

    /** Every user of the tenant, the administrators included, with each address Entra knows them by. */
    public List<JsonNode> usersWithAddresses() {
        return graph.list(USERS + "?" + SELECT + userSelect() + "," + IDENTITIES + "," + OTHER_MAILS + TOP,
                Integer.MAX_VALUE);
    }

    /** The addresses of a user from {@link #usersWithAddresses}: contact, other, and those they sign in with. */
    public static Set<String> addresses(final JsonNode u) {
        final Set<String> out = new LinkedHashSet<>(strings(u.path(OTHER_MAILS)));
        if (text(u, MAIL) != null) {
            out.add(text(u, MAIL));
        }
        for (final JsonNode i : u.path(IDENTITIES)) {
            if (EMAIL_ADDRESS.equals(text(i, SIGN_IN_TYPE))) {
                out.add(text(i, ISSUER_ASSIGNED_ID));
            }
        }
        return out;
    }

    public JsonNode getOrNull(final String path) {
        try {
            return graph.get(path);
        } catch (final GraphException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    /** An object made lately, waiting for it to reach every replica; null when it is really gone. */
    public JsonNode getWhenThere(final String path) {
        try {
            return whenThere(() -> graph.get(path));
        } catch (final GraphException e) {
            if (!missing(e)) {
                throw e;
            }
            return null;
        }
    }

    /**
     * A group's or user's members or memberships. Right after the object is created, Graph can answer that it does
     * not exist; those reads are retried for a few seconds.
     */
    public List<JsonNode> related(final String path) {
        return related(path, SCAN_LIMIT);
    }

    public List<JsonNode> related(final String path, final int max) {
        for (int attempt = 1; ; attempt++) {
            try {
                return graph.list(path, max);
            } catch (final GraphException e) {
                if (e.status() != 404 || attempt == SETTLE_ATTEMPTS) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    /** Waits before reading again: longer each time, up to a second. */
    public static void pause(final int attempt) {
        try {
            Thread.sleep(Math.min(SETTLE_PAUSE_MS * attempt, SETTLE_MAX_PAUSE_MS));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for Microsoft Graph", e);
        }
    }

    public String userSelect() {
        final List<String> fields = new ArrayList<>(List.of(GRAPH_ID, UPN, BUSINESS_PHONES, GRAPH_ACCOUNT_ENABLED,
                CREATED_DATE_TIME, PASSWORD_CHANGED));
        fields.addAll(USER_PROPERTIES.values());
        USER_EXTENSIONS.forEach(x -> fields.add(tenant.ext(x)));
        return String.join(",", new LinkedHashSet<>(fields));
    }

    public String groupSelect() {
        final List<String> fields = new ArrayList<>(List.of(GRAPH_ID, CREATED_DATE_TIME));
        fields.addAll(GROUP_PROPERTIES.values());
        GROUP_EXTENSIONS.forEach(x -> fields.add(tenant.ext(x)));
        return String.join(",", fields);
    }

    /** A user's attributes under their LDAP names; only those with a value. */
    public Map<String, List<String>> userAttributes(final JsonNode u) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        USER_PROPERTIES.forEach((attr, prop) -> put(attrs, attr, text(u, prop)));
        final List<String> phones = strings(u.path(BUSINESS_PHONES));
        if (!phones.isEmpty()) {
            attrs.put(TELEPHONE_NUMBER, List.of(phones.getFirst()));
        }
        for (final String x : USER_EXTENSIONS) {
            final List<String> v = strings(u.path(tenant.ext(x)));
            if (!v.isEmpty()) {
                attrs.put(x, v);
            }
        }
        return attrs;
    }

    /** A group's attributes under their LDAP names, without its account level. */
    public Map<String, List<String>> groupAttributes(final JsonNode g) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        GROUP_PROPERTIES.forEach((attr, prop) -> put(attrs, attr, text(g, prop)));
        for (final String x : GROUP_EXTENSIONS) {
            if (!EXT_ACCOUNT_LEVEL.equals(x)) {
                put(attrs, x, text(g, tenant.ext(x)));
            }
        }
        return attrs;
    }

    // ---- building ---------------------------------------------------------------

    /** A new user: the sign-in name from the uid, an email sign-in when there is an address, and the attributes. */
    public Map<String, Object> newUser(final String uid, final String userType, final String source,
                                       final Map<String, List<String>> values) {
        final Map<String, Object> u = new LinkedHashMap<>();
        u.put(GRAPH_ACCOUNT_ENABLED, true);
        u.put(MAIL_NICKNAME, nickname(uid));
        u.put(UPN, signInName(uid));
        // Graph wants a password; nobody knows or needs this one: people sign in with an emailed code.
        u.put(PASSWORD_PROFILE, Map.of(PASSWORD, unknownPassword(), FORCE_CHANGE, true));
        final List<String> mail = values.getOrDefault(MAIL, List.of());
        if (entra.emailSignIn() && !mail.isEmpty()) {
            u.put(IDENTITIES, List.of(emailIdentity(mail.getFirst())));
        }
        userFields(u, values, false);
        u.put(tenant.ext(UID), uid);
        u.put(tenant.ext(ACME_USER_TYPE), userType);
        u.put(tenant.ext(ACME_SOURCE), source);
        return u;
    }

    /** Graph user properties and extensions for the given LDAP attributes; empty values clear them on a change. */
    public void userFields(final Map<String, Object> u, final Map<String, List<String>> values,
                           final boolean clear) {
        values.forEach((attr, vals) -> {
            if (vals.isEmpty() && !clear) {
                return;
            }
            if (USER_PROPERTIES.containsKey(attr)) {
                u.put(USER_PROPERTIES.get(attr), firstOrNull(vals));
            } else if (TELEPHONE_NUMBER.equals(attr)) {
                u.put(BUSINESS_PHONES, vals.stream().limit(1).toList());
            } else if (ACME_POLICY_NUMBER.equals(attr)) {
                u.put(tenant.ext(attr), vals.isEmpty() ? null : vals);
            } else if (USER_EXTENSIONS.contains(attr)) {
                u.put(tenant.ext(attr), firstOrNull(vals));
            }
        });
    }

    /** A new account (or underwriting company): a security group with its level and number. */
    public Map<String, Object> newGroup(final String level, final String cn, final String source,
                                        final String displayName) {
        final Map<String, Object> g = new LinkedHashMap<>();
        g.put(GRAPH_DISPLAY_NAME, displayName == null ? cn : displayName);
        g.put(MAIL_ENABLED, false);
        g.put(SECURITY_ENABLED, true);
        g.put(MAIL_NICKNAME, GROUP_NICKNAME_PREFIX + nickname(level + "-" + cn));
        g.put(tenant.ext(CN), cn);
        g.put(tenant.ext(EXT_ACCOUNT_LEVEL), level);
        g.put(tenant.ext(ACME_SOURCE), source);
        return g;
    }

    public String signInName(final String uid) {
        return nickname(uid) + "@" + domain();
    }

    public static String nickname(final String s) {
        return NOT_NICKNAME.matcher(s).replaceAll("_");
    }

    public boolean emailSignIn() {
        return entra.emailSignIn();
    }

    /**
     * The person's identities with their sign-in address changed. The mail property is only contact information:
     * Entra's sign-in page looks for the emailAddress identity, which must be unique in the tenant.
     */
    public List<Object> identitiesWith(final String userId, final String mail) {
        if (mail == null) {
            throw ApiException.badRequest("Email cannot be empty: it is the address they sign in with");
        }
        final List<Object> out = new ArrayList<>();
        final JsonNode user = whenThere(() -> graph.get(USERS + "/" + userId + "?" + SELECT + IDENTITIES));
        for (final JsonNode i : user.path(IDENTITIES)) {
            if (!EMAIL_ADDRESS.equals(text(i, SIGN_IN_TYPE))) {
                out.add(i);
            }
        }
        out.add(emailIdentity(mail));
        return out;
    }

    private Map<String, String> emailIdentity(final String mail) {
        return Map.of(SIGN_IN_TYPE, EMAIL_ADDRESS, ISSUER, domain(), ISSUER_ASSIGNED_ID, mail);
    }

    private String domain() {
        return entra.domain().orElseThrow(() -> new IllegalStateException(
                "entra.domain (ENTRA_DOMAIN) is not set: run entra/setup.sh"));
    }

    private static String unknownPassword() {
        final byte[] b = new byte[PASSWORD_BYTES];
        RANDOM.nextBytes(b);
        return PASSWORD_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    // ---- writing ----------------------------------------------------------------

    /** Writes a user; Entra's answer to an address already in use becomes one a person can act on. */
    public static <T> T writeUser(final Supplier<T> write, final String mail) {
        try {
            return write.get();
        } catch (final GraphException e) {
            if (e.status() == 400 && mail != null && e.getMessage().contains(PROXY_ADDRESSES)) {
                throw ApiException.conflict("Someone already signs in with " + mail + ". Each person needs their own "
                        + "address; if your mailbox supports it, add a tag, such as name+agent@example.com");
            }
            throw e;
        }
    }

    public static void writeUser(final Runnable write, final String mail) {
        writeUser(() -> {
            write.run();
            return null;
        }, mail);
    }

    /** Adds a member to a group; nothing happens when it is one already. */
    public void addMember(final String groupId, final String memberId) {
        refer(() -> graph.post(GROUPS + "/" + groupId + MEMBERS + REF,
                Map.of(GRAPH_ODATA_ID, entra.graphUrl() + DIRECTORY_OBJECTS + memberId)));
    }

    /**
     * A write that names two objects, such as a group and its new member.
     *
     * @return Graph's answer, or null when what was to be added is there already
     */
    private static JsonNode refer(final Supplier<JsonNode> write) {
        try {
            return whenThere(write);
        } catch (final GraphException e) {
            if ((e.status() == 400 || e.status() == 409) && e.getMessage().contains(ALREADY_EXIST)) {
                return null;
            }
            throw e;
        }
    }

    /**
     * Makes a request about an object that should be there. One only seconds old can be refused as not found while it
     * reaches every replica, so that is retried for up to about 20 seconds.
     */
    public static <T> T whenThere(final Supplier<T> request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return request.get();
            } catch (final GraphException e) {
                if (!missing(e) || attempt == WRITE_SETTLE_ATTEMPTS) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    /** Removes a member from a group; nothing happens when it is not one. */
    public void removeMember(final String groupId, final String memberId) {
        revoke(GROUPS + "/" + groupId + MEMBERS + "/" + memberId + REF, () -> related(GROUPS + "/" + groupId + MEMBERS
                + "?" + SELECT + GRAPH_ID, Integer.MAX_VALUE).stream()
                .anyMatch(m -> memberId.equals(text(m, GRAPH_ID))));
    }

    /**
     * Assigns exactly the wanted app roles of acme-insurance-api.
     *
     * @param had role ID to assignment ID, as {@link #assignments} reads them
     * @return the same for the roles held now; the ID is null for one that was there although {@code had} lacked it
     */
    public Map<String, String> assignRoles(final String userId, final Map<String, String> had,
                                           final Set<String> want) {
        final Map<String, String> now = new LinkedHashMap<>(had);
        for (final String roleId : want) {
            if (!had.containsKey(roleId)) {
                final JsonNode made = refer(() -> graph.post(USERS + "/" + userId + APP_ROLE_ASSIGNMENTS,
                        Map.of(GRAPH_PRINCIPAL_ID, userId, GRAPH_RESOURCE_ID, tenant.apiServicePrincipal(),
                                GRAPH_APP_ROLE_ID, roleId)));
                now.put(roleId, made == null ? null : text(made, GRAPH_ID));
            }
        }
        had.forEach((roleId, assignmentId) -> {
            if (!want.contains(roleId)) {
                final String id = assignmentId == null ? assignment(userId, roleId) : assignmentId;
                revoke(USERS + "/" + userId + APP_ROLE_ASSIGNMENTS + "/" + id,
                        () -> assignments(userId).containsKey(roleId));
                now.remove(roleId);
            }
        });
        return now;
    }

    /** The app roles of acme-insurance-api a person holds: role ID to assignment ID. */
    public Map<String, String> assignments(final String userId) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final JsonNode a : related(USERS + "/" + userId + APP_ROLE_ASSIGNMENTS)) {
            if (tenant.apiServicePrincipal().equals(text(a, GRAPH_RESOURCE_ID))) {
                out.put(text(a, GRAPH_APP_ROLE_ID), text(a, GRAPH_ID));
            }
        }
        return out;
    }

    public void deleteIfThere(final String path) {
        try {
            whenThere(() -> {
                graph.delete(path);
                return null;
            });
        } catch (final GraphException e) {
            if (!missing(e)) {
                throw e;
            }
        }
    }

    /** The ID of an assignment Graph says is there, though a read did not show it yet. */
    private String assignment(final String userId, final String roleId) {
        for (int attempt = 1; attempt <= WRITE_SETTLE_ATTEMPTS; attempt++) {
            final String id = assignments(userId).get(roleId);
            if (id != null) {
                return id;
            }
            pause(attempt);
        }
        throw notRevoked();
    }

    /**
     * Takes a grant away. Graph can refuse a grant only seconds old as not found, and it then stays: so that is
     * retried, and a grant still listed at the end is an error, never taken for gone.
     */
    private void revoke(final String path, final BooleanSupplier listed) {
        try {
            whenThere(() -> {
                graph.delete(path);
                return null;
            });
        } catch (final GraphException e) {
            if (!missing(e)) {
                throw e;
            }
            if (listed.getAsBoolean()) {
                throw notRevoked();
            }
        }
    }

    private static ApiException notRevoked() {
        return ApiException.conflict("Entra has not taken this grant away yet; try again in a minute");
    }

    /** Graph says an object is not there with a 404, or with a 400 when it is one the request refers to. */
    private static boolean missing(final GraphException e) {
        return e.status() == 404 || e.status() == 400 && e.getMessage().contains(NOT_EXIST);
    }

    // ---- JSON -------------------------------------------------------------------

    /** A field's text, or null when it is missing or null. */
    public static String text(final JsonNode n, final String field) {
        final JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static String firstOrNull(final List<String> values) {
        return values.isEmpty() ? null : values.getFirst();
    }

    private static List<String> strings(final JsonNode n) {
        final List<String> out = new ArrayList<>();
        if (n.isArray()) {
            n.forEach(v -> {
                if (!v.isNull() && !v.asText().isBlank()) {
                    out.add(v.asText());
                }
            });
        } else if (!n.isMissingNode() && !n.isNull() && !n.asText().isBlank()) {
            out.add(n.asText());
        }
        return out;
    }

    private static void put(final Map<String, List<String>> attrs, final String attr, final String value) {
        if (value != null && !value.isBlank()) {
            attrs.put(attr, List.of(value));
        }
    }
}
