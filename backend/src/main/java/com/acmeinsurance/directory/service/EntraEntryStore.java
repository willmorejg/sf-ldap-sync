package com.acmeinsurance.directory.service;

import static com.acmeinsurance.common.Constants.ACME_ACCOUNT_DN;
import static com.acmeinsurance.common.Constants.ACME_ADDRESS_LINE2;
import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_FEATURE_DN;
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
import static com.acmeinsurance.common.Constants.GRAPH_ACCOUNT_ENABLED;
import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLES;
import static com.acmeinsurance.common.Constants.GRAPH_APP_ROLE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_EXTENSION_PREFIX;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.GRAPH_ODATA_ID;
import static com.acmeinsurance.common.Constants.GRAPH_PRINCIPAL_ID;
import static com.acmeinsurance.common.Constants.GRAPH_RESOURCE_ID;
import static com.acmeinsurance.common.Constants.GRAPH_VALUE;
import static com.acmeinsurance.common.Constants.JSON_ATTRIBUTES;
import static com.acmeinsurance.common.Constants.JSON_CN;
import static com.acmeinsurance.common.Constants.JSON_CREATED;
import static com.acmeinsurance.common.Constants.JSON_DEACTIVATED;
import static com.acmeinsurance.common.Constants.JSON_DELETABLE;
import static com.acmeinsurance.common.Constants.JSON_DELETED;
import static com.acmeinsurance.common.Constants.JSON_DESCRIPTION;
import static com.acmeinsurance.common.Constants.JSON_DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.JSON_DN;
import static com.acmeinsurance.common.Constants.JSON_EDITABLE;
import static com.acmeinsurance.common.Constants.JSON_ENTRY;
import static com.acmeinsurance.common.Constants.JSON_ID;
import static com.acmeinsurance.common.Constants.JSON_ITEMS;
import static com.acmeinsurance.common.Constants.JSON_KIND;
import static com.acmeinsurance.common.Constants.JSON_KIND_LABEL;
import static com.acmeinsurance.common.Constants.JSON_LABEL;
import static com.acmeinsurance.common.Constants.JSON_LABELS;
import static com.acmeinsurance.common.Constants.JSON_LIMIT;
import static com.acmeinsurance.common.Constants.JSON_LOCKED;
import static com.acmeinsurance.common.Constants.JSON_LOCKED_UNTIL_UNLOCKED;
import static com.acmeinsurance.common.Constants.JSON_MAIL;
import static com.acmeinsurance.common.Constants.JSON_MANAGED_BY;
import static com.acmeinsurance.common.Constants.JSON_META;
import static com.acmeinsurance.common.Constants.JSON_MODIFIED;
import static com.acmeinsurance.common.Constants.JSON_MODIFIED_BY;
import static com.acmeinsurance.common.Constants.JSON_PARENT_ID;
import static com.acmeinsurance.common.Constants.JSON_PARENT_LABEL;
import static com.acmeinsurance.common.Constants.JSON_PASSWORD_CHANGED;
import static com.acmeinsurance.common.Constants.JSON_PASSWORD_RESET;
import static com.acmeinsurance.common.Constants.JSON_RDN;
import static com.acmeinsurance.common.Constants.JSON_STATUS;
import static com.acmeinsurance.common.Constants.JSON_TEMPORARY_PASSWORD;
import static com.acmeinsurance.common.Constants.JSON_TRUNCATED;
import static com.acmeinsurance.common.Constants.JSON_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.Constants.KIND_AGENCY;
import static com.acmeinsurance.common.Constants.KIND_AGREEMENT;
import static com.acmeinsurance.common.Constants.KIND_BOOK;
import static com.acmeinsurance.common.Constants.KIND_CLIENT;
import static com.acmeinsurance.common.Constants.KIND_FEATURE;
import static com.acmeinsurance.common.Constants.KIND_PERMISSION;
import static com.acmeinsurance.common.Constants.KIND_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.Constants.L;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.MOBILE;
import static com.acmeinsurance.common.Constants.POSTAL_CODE;
import static com.acmeinsurance.common.Constants.SN;
import static com.acmeinsurance.common.Constants.SOURCE_MANUAL;
import static com.acmeinsurance.common.Constants.ST;
import static com.acmeinsurance.common.Constants.STREET;
import static com.acmeinsurance.common.Constants.TELEPHONE_NUMBER;
import static com.acmeinsurance.common.Constants.TITLE;
import static com.acmeinsurance.common.Constants.UID;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_CREATE;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_DELETE;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_LOCK;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_PASSWORD_RESET;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_UNLOCK;
import static com.acmeinsurance.directory.service.EntryRules.ACTION_UPDATE;
import static com.acmeinsurance.directory.service.EntryRules.IS_REQUIRED;
import static com.acmeinsurance.directory.service.EntryRules.LOOKUP_LIMIT;
import static com.acmeinsurance.directory.service.EntryRules.actor;
import static com.acmeinsurance.directory.service.EntryRules.editable;
import static com.acmeinsurance.directory.service.EntryRules.fullName;
import static com.acmeinsurance.directory.service.EntryRules.single;
import static com.acmeinsurance.directory.service.EntryRules.sourceName;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.graph.GraphException;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.DirectoryConfig;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.db.AuditLog;
import com.acmeinsurance.directory.model.FieldDef;
import com.acmeinsurance.directory.model.KindDef;
import com.acmeinsurance.directory.model.Kinds;
import com.fasterxml.jackson.databind.JsonNode;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * InsureDirectory's entries in Microsoft Entra ID, through Microsoft Graph (DIRECTORY=entra; docs/entra.md):
 * <ul>
 * <li>People are users. Standard fields map to Graph's user properties; the rest (uid, user type, policy numbers,
 * source, ...) are directory extensions owned by the acme-insurance-api app registration.</li>
 * <li>Agencies, agreements, books, clients and underwriting companies are security groups, told apart by the
 * acmeAccountLevel extension. An agreement is a member of its agency, a book of its agreement.</li>
 * <li>Features and permissions are acme-insurance-api's app roles (feature.permission, or the feature alone when
 * it has no permissions). They are read-only here: entra/tenant.json defines them.</li>
 * <li>An account grant is membership of the account's group; a feature grant is an app role assignment.</li>
 * </ul>
 * The ownership rules and the JSON are those of {@link LdapEntryStore}.
 */
@ApplicationScoped
public class EntraEntryStore implements EntryStore {

    /** Group kinds: a group's acmeAccountLevel is its kind's ID. */
    private static final Set<String> GROUP_KINDS =
            Set.of(KIND_AGENCY, KIND_AGREEMENT, KIND_BOOK, KIND_CLIENT, KIND_UNDERWRITING_COMPANY);
    /** Kinds an account grant may name (a person's memberships of other groups are not grants). */
    private static final Set<String> ACCOUNT_KINDS = Set.of(KIND_AGENCY, KIND_AGREEMENT, KIND_BOOK, KIND_CLIENT);
    private static final String FEATURE_ID_PREFIX = "feature:";
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern NOT_NICKNAME = Pattern.compile("[^A-Za-z0-9._-]");
    /** Most users or groups read to answer one list or search (the match is made here). */
    private static final int SCAN_LIMIT = 5000;
    private static final String PERMISSION_SEPARATOR = ".";
    /** Read-after-write: up to 10 reads, 150 ms apart at first, then up to 1 s apart (about 7 s in all). */
    private static final int SETTLE_ATTEMPTS = 10;
    private static final long SETTLE_PAUSE_MS = 150;
    private static final long SETTLE_MAX_PAUSE_MS = 1000;
    /** Writes that name a new object: about 20 s, on top of the Graph client's own retries. */
    private static final int WRITE_SETTLE_ATTEMPTS = 18;
    private static final String PATH_SEPARATOR = " / ";

    // Graph: paths and user and group properties
    private static final String USERS = "/users";
    private static final String GROUPS = "/groups";
    private static final String MEMBER_OF_GROUPS = "/memberOf/microsoft.graph.group";
    private static final String MEMBER_GROUPS = "/members/microsoft.graph.group";
    private static final String MEMBERS = "/members";
    private static final String REF = "/$ref";
    private static final String APP_ROLE_ASSIGNMENTS = "/appRoleAssignments";
    private static final String DIRECTORY_OBJECTS = "/directoryObjects/";
    private static final String FILTER = "?$filter=";
    private static final String SELECT = "$select=";
    private static final String TOP = "&$top=999";
    private static final String EQ = " eq ";
    private static final String AND = " and ";
    private static final String UPN = "userPrincipalName";
    private static final String MAIL_NICKNAME = "mailNickname";
    private static final String PASSWORD_PROFILE = "passwordProfile";
    private static final String PASSWORD = "password";
    private static final String FORCE_CHANGE = "forceChangePasswordNextSignIn";
    private static final String IDENTITIES = "identities";
    private static final String SIGN_IN_TYPE = "signInType";
    private static final String EMAIL_ADDRESS = "emailAddress";
    private static final String ISSUER = "issuer";
    private static final String ISSUER_ASSIGNED_ID = "issuerAssignedId";
    private static final String BUSINESS_PHONES = "businessPhones";
    private static final String CREATED_DATE_TIME = "createdDateTime";
    private static final String PASSWORD_CHANGED = "lastPasswordChangeDateTime";
    private static final String MAIL_ENABLED = "mailEnabled";
    private static final String SECURITY_ENABLED = "securityEnabled";
    private static final String GRAPH_DISPLAY_NAME = "displayName";
    private static final String GRAPH_DESCRIPTION = "description";
    private static final String GRAPH_IS_ENABLED = "isEnabled";
    private static final String GROUP_NICKNAME_PREFIX = "acct-";

    /** LDAP attribute to Graph user property; telephoneNumber is businessPhones, a list. */
    private static final Map<String, String> USER_PROPERTIES = Map.ofEntries(
            Map.entry(GIVEN_NAME, "givenName"), Map.entry(SN, "surname"), Map.entry(CN, GRAPH_DISPLAY_NAME),
            Map.entry(MAIL, "mail"), Map.entry(MOBILE, "mobilePhone"), Map.entry(STREET, "streetAddress"),
            Map.entry(L, "city"), Map.entry(ST, "state"), Map.entry(POSTAL_CODE, "postalCode"),
            Map.entry(TITLE, "jobTitle"), Map.entry(EMPLOYEE_NUMBER, "employeeId"),
            Map.entry(DEPARTMENT_NUMBER, "department"));
    /** LDAP attributes kept as directory extensions on users (acmePolicyNumber holds several values). */
    private static final List<String> USER_EXTENSIONS = List.of(UID, DISPLAY_NAME, ACME_ADDRESS_LINE2,
            ACME_POLICY_NUMBER, ACME_SALESFORCE_ID, ACME_SOURCE, ACME_USER_TYPE, ACME_DEACTIVATED);
    private static final Map<String, String> GROUP_PROPERTIES =
            Map.of(DISPLAY_NAME, GRAPH_DISPLAY_NAME, DESCRIPTION, GRAPH_DESCRIPTION);
    private static final List<String> GROUP_EXTENSIONS =
            List.of(CN, EXT_ACCOUNT_LEVEL, ACME_SALESFORCE_ID, ACME_SOURCE, ACME_UNDERWRITING_COMPANY_DN);

    /** A user or group as read, in LDAP terms. */
    private record Loaded(KindDef kind, String id, JsonNode node, Map<String, List<String>> attrs,
                          Map<String, String> labels, String parentId, String parentLabel, String label, String dn,
                          Map<String, String> assignments) {
    }

    /** One of acme-insurance-api's app roles: value feature.permission, or the feature alone. */
    private record Role(String id, String value, String feature, String permission, String displayName,
                        String description) {
    }

    private final GraphClient graph;
    private final Kinds kinds;
    private final AuditLog audit;
    private final EntraConfig entra;
    private final int listLimit;
    private final AtomicReference<List<Role>> roles = new AtomicReference<>();
    private final AtomicReference<String> apiServicePrincipal = new AtomicReference<>();

    public EntraEntryStore(final GraphClient graph, final Kinds kinds, final AuditLog audit, final EntraConfig entra,
                           final DirectoryConfig cfg) {
        this.graph = graph;
        this.kinds = kinds;
        this.audit = audit;
        this.entra = entra;
        this.listLimit = cfg.query().listLimit();
    }

    // ---- reading ----------------------------------------------------------------

    @Override
    public Map<String, Object> list(final String kindId, final String q, final String parentId) {
        final KindDef k = kind(kindId);
        final String parentLabel = parentId == null || parentId.isBlank() ? null : parent(k, parentId).label();
        final List<Map<String, Object>> items = new ArrayList<>();
        boolean truncated = false;
        for (final Loaded e : find(k, q, parentId)) {
            if (items.size() == listLimit) {
                truncated = true;
                break;
            }
            items.add(summary(e));
        }
        items.sort(Comparator.comparing(m -> String.valueOf(m.get(JSON_RDN)).toLowerCase(Locale.ROOT)));
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(JSON_KIND, k.id());
        out.put(JSON_PARENT_ID, parentId);
        out.put(JSON_PARENT_LABEL, parentLabel);
        out.put(JSON_TRUNCATED, truncated);
        out.put(JSON_LIMIT, listLimit);
        out.put(JSON_ITEMS, items);
        return out;
    }

    @Override
    public Map<String, Object> get(final String kindId, final String id) {
        final KindDef k = kind(kindId);
        return view(load(k, id));
    }

    @Override
    public List<Map<String, Object>> lookup(final String kindIds, final String q) {
        final List<Map<String, Object>> out = new ArrayList<>();
        if (kindIds == null || kindIds.isBlank()) {
            return out;
        }
        for (final String kindId : kindIds.split(",")) {
            final KindDef k = kind(kindId.trim());
            for (final Loaded e : find(k, q, null).stream().limit(LOOKUP_LIMIT).toList()) {
                final Map<String, Object> m = new LinkedHashMap<>();
                m.put(JSON_ID, e.id());
                m.put(JSON_DN, e.dn());
                m.put(JSON_KIND, k.id());
                m.put(JSON_KIND_LABEL, k.label());
                m.put(JSON_LABEL, label(e));
                m.put(JSON_DISPLAY_NAME, first(e.attrs(), DISPLAY_NAME));
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get(JSON_LABEL)).toLowerCase(Locale.ROOT)));
        return out;
    }

    // ---- changing ---------------------------------------------------------------

    @Override
    public Map<String, Object> create(final Session session, final String kindId, final Map<String, Object> body) {
        final KindDef k = kind(kindId);
        refuseRoles(k);
        final Map<String, List<String>> values = EntryRules.values(k, body, EntraEntryStore::isReference);
        EntryRules.requireFields(k, values);
        final String id;
        final String dn;
        if (k.person()) {
            if (values.getOrDefault(CN, List.of()).isEmpty()) {
                values.put(CN, List.of(fullName(values.get(GIVEN_NAME), values.get(SN))));
            }
            final String uid = single(values.get(UID), UID);
            if (!users(ext(UID) + EQ + GraphClient.literal(uid), 1).isEmpty()) {
                throw ApiException.conflict("The user name " + uid + " is taken");
            }
            final JsonNode created = graph.post(USERS, newUser(k, uid, values));
            id = created.path(GRAPH_ID).asText();
            dn = created.path(UPN).asText(upn(uid));
            grant(id, List.of(), values.getOrDefault(ACME_ACCOUNT_DN, List.of()));
            assign(id, Map.of(), values.getOrDefault(ACME_FEATURE_DN, List.of()));
        } else {
            final String cn = single(values.get(CN), CN);
            final String parentId = body == null ? null : (String) body.get(JSON_PARENT_ID);
            final Loaded parent = k.parentKind() == null ? null : parent(k, parentId);
            if (taken(k, cn, parent)) {
                throw ApiException.conflict(k.label() + " " + cn + " already exists"
                        + (parent == null ? "" : " under " + parent.label()));
            }
            final JsonNode created = graph.post(GROUPS, newGroup(k, cn, values));
            id = created.path(GRAPH_ID).asText();
            if (parent != null) {
                try {
                    addMember(parent.id(), id);
                } catch (final GraphException e) {
                    // Without its parent the group is not an agreement or book of anything: take it back.
                    graph.delete(GROUPS + "/" + id);
                    throw e;
                }
            }
            dn = parent == null ? cn : parent.label() + PATH_SEPARATOR + cn;
        }
        audit.log(actor(session), ACTION_CREATE, k.id(), dn, "attributes: " + String.join(", ",
                values.entrySet().stream().filter(x -> !x.getValue().isEmpty()).map(Map.Entry::getKey).toList()));
        return view(settled(k, id, e -> reflects(e, values)));
    }

    @Override
    public Map<String, Object> update(final Session session, final String kindId, final String id,
                                      final Map<String, Object> body) {
        final KindDef k = kind(kindId);
        refuseRoles(k);
        final Loaded e = load(k, id);
        final String owner = EntryRules.owner(first(e.attrs(), ACME_SOURCE));
        final Set<String> editable = editable(k, owner);
        final Map<String, List<String>> wanted = EntryRules.values(k, body, EntraEntryStore::isReference);
        if (k.person() && wanted.containsKey(CN) && wanted.get(CN).isEmpty()) {
            wanted.put(CN, List.of(fullName(wanted.getOrDefault(GIVEN_NAME, e.attrs().get(GIVEN_NAME)),
                    wanted.getOrDefault(SN, e.attrs().get(SN)))));
        }
        final Map<String, List<String>> changes = new LinkedHashMap<>();
        for (final Map.Entry<String, List<String>> w : wanted.entrySet()) {
            final FieldDef f = k.field(w.getKey()).orElseThrow();
            if (Set.copyOf(e.attrs().getOrDefault(f.attribute(), List.of())).equals(Set.copyOf(w.getValue()))) {
                continue;
            }
            if (f.attribute().equalsIgnoreCase(k.rdnAttribute())) {
                throw ApiException.badRequest(f.label() + " cannot be changed");
            }
            if (f.required() && w.getValue().isEmpty()) {
                throw ApiException.badRequest(f.label() + IS_REQUIRED);
            }
            if (!editable.contains(f.attribute())) {
                throw ApiException.conflict(f.label() + " is maintained by " + sourceName(owner) + "; change it there");
            }
            changes.put(f.attribute(), w.getValue());
        }
        if (!changes.isEmpty()) {
            apply(e, changes);
            audit.log(actor(session), ACTION_UPDATE, k.id(), e.dn(), "changed: " + String.join(", ",
                    changes.keySet()));
        }
        return view(settled(k, id, x -> reflects(x, changes)));
    }

    @Override
    public Map<String, Object> delete(final Session session, final String kindId, final String id) {
        final KindDef k = kind(kindId);
        refuseRoles(k);
        final Loaded e = load(k, id);
        final String owner = EntryRules.owner(first(e.attrs(), ACME_SOURCE));
        if (owner != null) {
            throw ApiException.conflict("This entry is maintained by " + sourceName(owner)
                    + "; remove it there, or the next sync recreates it");
        }
        if (k.person()) {
            graph.delete(USERS + "/" + id);
        } else {
            if (k.childKind() != null && !related(GROUPS + "/" + id + MEMBER_GROUPS + "?" + SELECT + GRAPH_ID)
                    .isEmpty()) {
                throw ApiException.conflict("This " + k.label().toLowerCase(Locale.ROOT)
                        + " has entries below it; delete them first");
            }
            graph.delete(GROUPS + "/" + id);
        }
        audit.log(actor(session), ACTION_DELETE, k.id(), e.dn(), null);
        return Map.of(JSON_DELETED, true, JSON_DN, e.dn());
    }

    /** Locks a person: their account is disabled, so they cannot sign in until unlocked. */
    @Override
    public Map<String, Object> lock(final Session session, final String kindId, final String id) {
        final KindDef k = personKind(kindId);
        final Loaded e = load(k, id);
        if (e.node().path(GRAPH_ACCOUNT_ENABLED).asBoolean(true)) {
            graph.patch(USERS + "/" + id, Map.of(GRAPH_ACCOUNT_ENABLED, false));
            audit.log(actor(session), ACTION_LOCK, k.id(), e.dn(), null);
        }
        return view(settled(k, id, x -> !enabled(x)));
    }

    /** Enables the account again, unless the person's source deactivated them. */
    @Override
    public Map<String, Object> unlock(final Session session, final String kindId, final String id) {
        final KindDef k = personKind(kindId);
        final Loaded e = load(k, id);
        if (first(e.attrs(), ACME_DEACTIVATED) != null) {
            throw ApiException.conflict("Deactivated by " + sourceName(EntryRules.owner(first(e.attrs(),
                    ACME_SOURCE))) + ", which would lock them again; reactivate them there");
        }
        if (!e.node().path(GRAPH_ACCOUNT_ENABLED).asBoolean(true)) {
            graph.patch(USERS + "/" + id, Map.of(GRAPH_ACCOUNT_ENABLED, true));
            audit.log(actor(session), ACTION_UNLOCK, k.id(), e.dn(), null);
        }
        return view(settled(k, id, EntraEntryStore::enabled));
    }

    /** A random temporary password that Entra makes them change at their next sign-in; returned once. */
    @Override
    public Map<String, Object> resetPassword(final Session session, final String kindId, final String id) {
        final KindDef k = personKind(kindId);
        final Loaded e = load(k, id);
        final String password = EntryRules.temporaryPassword();
        graph.patch(USERS + "/" + id, Map.of(PASSWORD_PROFILE, Map.of(PASSWORD, password, FORCE_CHANGE, true)));
        audit.log(actor(session), ACTION_PASSWORD_RESET, k.id(), e.dn(), null);
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(JSON_TEMPORARY_PASSWORD, password);
        out.put(JSON_ENTRY, view(load(k, id)));
        return out;
    }

    // ---- finding and loading ------------------------------------------------------

    private KindDef kind(final String id) {
        return kinds.find(id).orElseThrow(() -> ApiException.notFound("no such kind of entry: " + id));
    }

    private KindDef personKind(final String id) {
        final KindDef k = kind(id);
        if (!k.person()) {
            throw ApiException.badRequest(k.plural() + " have no password or lock");
        }
        return k;
    }

    private static void refuseRoles(final KindDef k) {
        if (KIND_FEATURE.equals(k.id()) || KIND_PERMISSION.equals(k.id())) {
            throw ApiException.badRequest("In Entra, features and permissions are app roles of acme-insurance-api: "
                    + "change them in entra/tenant.json and run entra/setup.sh");
        }
    }

    /** Entries of a kind (below a parent, for agreements, books and permissions) whose names contain q. */
    private List<Loaded> find(final KindDef k, final String q, final String parentId) {
        final List<Loaded> all;
        if (k.person()) {
            all = users(ext(ACME_USER_TYPE) + EQ + GraphClient.literal(k.userType()), SCAN_LIMIT).stream()
                    .map(u -> person(k, u)).toList();
        } else if (GROUP_KINDS.contains(k.id())) {
            all = accountsOf(k, parentId);
        } else {
            all = roleEntries(k, parentId);
        }
        if (q == null || q.isBlank()) {
            return all;
        }
        final String needle = q.trim().toLowerCase(Locale.ROOT);
        return all.stream().filter(e -> searchable(e).stream()
                .anyMatch(v -> v.toLowerCase(Locale.ROOT).contains(needle))).toList();
    }

    private List<Loaded> accountsOf(final KindDef k, final String parentId) {
        final List<JsonNode> nodes;
        if (k.parentKind() == null) {
            nodes = groups(ext(EXT_ACCOUNT_LEVEL) + EQ + GraphClient.literal(k.id()), SCAN_LIMIT);
        } else {
            if (parentId == null || parentId.isBlank()) {
                return groups(ext(EXT_ACCOUNT_LEVEL) + EQ + GraphClient.literal(k.id()), SCAN_LIMIT).stream()
                        .map(g -> group(k, g, null)).toList();
            }
            final Loaded parent = parent(k, parentId);
            nodes = related(GROUPS + "/" + parent.id() + MEMBER_GROUPS + "?" + SELECT + groupSelect()).stream()
                    .filter(g -> k.id().equals(text(g, ext(EXT_ACCOUNT_LEVEL)))).toList();
            return nodes.stream().map(g -> group(k, g, parent)).toList();
        }
        return nodes.stream().map(g -> group(k, g, null)).toList();
    }

    private Loaded load(final KindDef k, final String id) {
        final String noSuch = "no such " + k.label().toLowerCase(Locale.ROOT);
        if (KIND_FEATURE.equals(k.id()) || KIND_PERMISSION.equals(k.id())) {
            return roleEntries(k, null).stream().filter(e -> e.id().equals(id)).findFirst()
                    .orElseThrow(() -> ApiException.notFound(noSuch));
        }
        if (id == null || !OBJECT_ID.matcher(id).matches()) {
            throw ApiException.notFound(noSuch);
        }
        if (k.person()) {
            final JsonNode u = getOrNull(USERS + "/" + id + "?" + SELECT + userSelect());
            if (u == null || !k.userType().equals(text(u, ext(ACME_USER_TYPE)))) {
                throw ApiException.notFound(noSuch);
            }
            return withGrants(person(k, u));
        }
        final JsonNode g = getOrNull(GROUPS + "/" + id + "?" + SELECT + groupSelect());
        if (g == null || !k.id().equals(text(g, ext(EXT_ACCOUNT_LEVEL)))) {
            throw ApiException.notFound(noSuch);
        }
        final Loaded parent = k.parentKind() == null ? null : parentOf(g, kind(k.parentKind()));
        if (k.parentKind() != null && parent == null) {
            throw ApiException.notFound(noSuch);
        }
        return withCompanyLabel(group(k, g, parent));
    }

    /**
     * Reads an entry until it shows what was just written. Graph is eventually consistent: for a few seconds after a
     * write, a read can reach a replica without it (an object not found, a property not yet changed). Gives up after
     * about 7 seconds and returns what it read last (or the not found).
     */
    private Loaded settled(final KindDef k, final String id, final Predicate<Loaded> done) {
        ApiException missing = null;
        Loaded last = null;
        for (int attempt = 1; attempt <= SETTLE_ATTEMPTS; attempt++) {
            try {
                last = load(k, id);
                if (done.test(last)) {
                    return last;
                }
            } catch (final ApiException e) {
                if (e.status() != 404) {
                    throw e;
                }
                missing = e;
            } catch (final GraphException e) {
                if (e.status() != 404) {
                    throw e;
                }
                missing = ApiException.notFound("no such " + k.label().toLowerCase(Locale.ROOT));
            }
            pause(attempt);
        }
        if (last == null) {
            throw missing;
        }
        return last;
    }

    /**
     * A group's or user's members or memberships. Right after the object is created, Graph can answer that it does
     * not exist; those reads are retried for a few seconds like {@link #settled}.
     */
    private List<JsonNode> related(final String path) {
        for (int attempt = 1; ; attempt++) {
            try {
                return graph.list(path, SCAN_LIMIT);
            } catch (final GraphException e) {
                if (e.status() != 404 || attempt == SETTLE_ATTEMPTS) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    /** Whether an entry shows the given values (as sets; an empty list means the attribute is gone). */
    private static boolean reflects(final Loaded e, final Map<String, List<String>> values) {
        for (final Map.Entry<String, List<String>> v : values.entrySet()) {
            if (!Set.copyOf(e.attrs().getOrDefault(v.getKey(), List.of())).equals(Set.copyOf(v.getValue()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean enabled(final Loaded e) {
        return e.node().path(GRAPH_ACCOUNT_ENABLED).asBoolean(true);
    }

    private static void pause(final int attempt) {
        try {
            Thread.sleep(Math.min(SETTLE_PAUSE_MS * attempt, SETTLE_MAX_PAUSE_MS));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for Microsoft Graph", e);
        }
    }

    private Loaded parent(final KindDef k, final String parentId) {
        if (k.parentKind() == null) {
            return null;
        }
        final KindDef pk = kind(k.parentKind());
        if (parentId == null || parentId.isBlank()) {
            throw ApiException.badRequest(k.plural() + " need a parent " + pk.label().toLowerCase(Locale.ROOT));
        }
        try {
            return settled(pk, parentId, x -> true);
        } catch (final ApiException _) {
            throw ApiException.notFound("no such " + pk.label().toLowerCase(Locale.ROOT));
        }
    }

    /** The group of the parent kind this group is a member of, with its own parents, for the label. */
    private Loaded parentOf(final JsonNode g, final KindDef parentKind) {
        for (final JsonNode p : related(GROUPS + "/" + text(g, GRAPH_ID) + MEMBER_OF_GROUPS + "?" + SELECT
                + groupSelect())) {
            if (parentKind.id().equals(text(p, ext(EXT_ACCOUNT_LEVEL)))) {
                final Loaded grand = parentKind.parentKind() == null ? null
                        : parentOf(p, kind(parentKind.parentKind()));
                return group(parentKind, p, grand);
            }
        }
        return null;
    }

    private JsonNode getOrNull(final String path) {
        try {
            return graph.get(path);
        } catch (final GraphException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    private List<JsonNode> users(final String filter, final int max) {
        return graph.list(USERS + FILTER + GraphClient.encode(filter) + "&" + SELECT + userSelect() + TOP, max);
    }

    private List<JsonNode> groups(final String filter, final int max) {
        return graph.list(GROUPS + FILTER + GraphClient.encode(filter) + "&" + SELECT + groupSelect() + TOP, max);
    }

    // ---- users ----------------------------------------------------------------------

    private Loaded person(final KindDef k, final JsonNode u) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        USER_PROPERTIES.forEach((attr, prop) -> put(attrs, attr, text(u, prop)));
        final List<String> phones = strings(u.path(BUSINESS_PHONES));
        if (!phones.isEmpty()) {
            attrs.put(TELEPHONE_NUMBER, List.of(phones.getFirst()));
        }
        for (final String x : USER_EXTENSIONS) {
            final List<String> v = strings(u.path(ext(x)));
            if (!v.isEmpty()) {
                attrs.put(x, v);
            }
        }
        final String id = text(u, GRAPH_ID);
        final String uid = first(attrs, UID);
        return new Loaded(k, id, u, attrs, new LinkedHashMap<>(), null, null, uid == null ? id : uid,
                text(u, UPN), new LinkedHashMap<>());
    }

    /** Adds account grants (group memberships) and feature grants (app role assignments) to a person. */
    private Loaded withGrants(final Loaded p) {
        final boolean accounts = p.kind().field(ACME_ACCOUNT_DN).isPresent();
        final boolean features = p.kind().field(ACME_FEATURE_DN).isPresent();
        if (accounts) {
            final List<String> held = new ArrayList<>();
            for (final JsonNode g : related(USERS + "/" + p.id() + MEMBER_OF_GROUPS + "?" + SELECT
                    + groupSelect())) {
                final String level = text(g, ext(EXT_ACCOUNT_LEVEL));
                if (ACCOUNT_KINDS.contains(level)) {
                    final KindDef gk = kind(level);
                    final Loaded account = group(gk, g, gk.parentKind() == null ? null
                            : parentOf(g, kind(gk.parentKind())));
                    held.add(account.id());
                    p.labels().put(account.id(), account.label());
                }
            }
            put(p.attrs(), ACME_ACCOUNT_DN, held);
        }
        if (features) {
            final Set<String> roleIds = new LinkedHashSet<>();
            for (final JsonNode a : related(USERS + "/" + p.id() + APP_ROLE_ASSIGNMENTS)) {
                if (apiServicePrincipal().equals(text(a, GRAPH_RESOURCE_ID))) {
                    roleIds.add(text(a, GRAPH_APP_ROLE_ID));
                    p.assignments().put(text(a, GRAPH_APP_ROLE_ID), text(a, GRAPH_ID));
                }
            }
            final List<String> grants = featureGrants(roleIds);
            grants.forEach(g -> p.labels().put(g, roleLabel(g)));
            put(p.attrs(), ACME_FEATURE_DN, grants);
        }
        return p;
    }

    private Map<String, Object> newUser(final KindDef k, final String uid, final Map<String, List<String>> values) {
        final Map<String, Object> u = new LinkedHashMap<>();
        u.put(GRAPH_ACCOUNT_ENABLED, true);
        u.put(MAIL_NICKNAME, nickname(uid));
        u.put(UPN, upn(uid));
        // Nobody knows this password: staff give a temporary one with Reset password, as with LDAP.
        u.put(PASSWORD_PROFILE, Map.of(PASSWORD, EntryRules.temporaryPassword() + "-" + EntryRules.temporaryPassword(),
                FORCE_CHANGE, true));
        final String mail = first(values, MAIL);
        if (entra.emailSignIn() && mail != null) {
            u.put(IDENTITIES, List.of(Map.of(SIGN_IN_TYPE, EMAIL_ADDRESS, ISSUER, domain(), ISSUER_ASSIGNED_ID, mail)));
        }
        userFields(u, values, false);
        u.put(ext(ACME_USER_TYPE), k.userType());
        u.put(ext(ACME_SOURCE), SOURCE_MANUAL);
        return u;
    }

    /** Graph user properties and extensions for the given LDAP attributes; empty values clear them on a change. */
    private void userFields(final Map<String, Object> u, final Map<String, List<String>> values, final boolean clear) {
        values.forEach((attr, vals) -> {
            if (vals.isEmpty() && !clear) {
                return;
            }
            if (USER_PROPERTIES.containsKey(attr)) {
                u.put(USER_PROPERTIES.get(attr), vals.isEmpty() ? null : vals.getFirst());
            } else if (TELEPHONE_NUMBER.equals(attr)) {
                u.put(BUSINESS_PHONES, vals.isEmpty() ? List.of() : List.of(vals.getFirst()));
            } else if (ACME_POLICY_NUMBER.equals(attr)) {
                u.put(ext(attr), vals.isEmpty() ? null : vals);
            } else if (USER_EXTENSIONS.contains(attr)) {
                u.put(ext(attr), vals.isEmpty() ? null : vals.getFirst());
            }
        });
    }

    private String upn(final String uid) {
        return nickname(uid) + "@" + domain();
    }

    private String domain() {
        return entra.domain().orElseThrow(() -> new IllegalStateException(
                "entra.domain (ENTRA_DOMAIN) is not set: run entra/setup.sh"));
    }

    // ---- groups ---------------------------------------------------------------------

    private Loaded group(final KindDef k, final JsonNode g, final Loaded parent) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        GROUP_PROPERTIES.forEach((attr, prop) -> put(attrs, attr, text(g, prop)));
        for (final String x : GROUP_EXTENSIONS) {
            if (!EXT_ACCOUNT_LEVEL.equals(x)) {
                put(attrs, x, text(g, ext(x)));
            }
        }
        final String cn = first(attrs, CN);
        final String label = parent == null ? cn : parent.label() + PATH_SEPARATOR + cn;
        return new Loaded(k, text(g, GRAPH_ID), g, attrs, new LinkedHashMap<>(),
                parent == null ? null : parent.id(), parent == null ? null : parent.label(), label, label,
                new LinkedHashMap<>());
    }

    private Loaded withCompanyLabel(final Loaded e) {
        final String company = first(e.attrs(), ACME_UNDERWRITING_COMPANY_DN);
        if (company != null) {
            final JsonNode c = OBJECT_ID.matcher(company).matches()
                    ? getOrNull(GROUPS + "/" + company + "?" + SELECT + groupSelect()) : null;
            e.labels().put(company, c == null ? company : text(c, ext(CN)));
        }
        return e;
    }

    private Map<String, Object> newGroup(final KindDef k, final String cn, final Map<String, List<String>> values) {
        final Map<String, Object> g = new LinkedHashMap<>();
        final String name = first(values, DISPLAY_NAME);
        g.put(GRAPH_DISPLAY_NAME, name == null ? cn : name);
        g.put(MAIL_ENABLED, false);
        g.put(SECURITY_ENABLED, true);
        g.put(MAIL_NICKNAME, GROUP_NICKNAME_PREFIX + nickname(k.id() + "-" + cn));
        final String description = first(values, DESCRIPTION);
        if (description != null) {
            g.put(GRAPH_DESCRIPTION, description);
        }
        g.put(ext(CN), cn);
        g.put(ext(EXT_ACCOUNT_LEVEL), k.id());
        g.put(ext(ACME_SOURCE), SOURCE_MANUAL);
        final String company = first(values, ACME_UNDERWRITING_COMPANY_DN);
        if (company != null) {
            g.put(ext(ACME_UNDERWRITING_COMPANY_DN), company);
        }
        return g;
    }

    /**
     * Adds a member to a group. A group or user only seconds old can be refused as not found while it reaches every
     * replica, so that is retried for up to about 20 seconds.
     */
    /** Whether the number is in use, as in LDAP: among the parent's groups, or among top-level groups of the kind. */
    private boolean taken(final KindDef k, final String cn, final Loaded parent) {
        if (parent == null) {
            return !groups(ext(EXT_ACCOUNT_LEVEL) + EQ + GraphClient.literal(k.id()) + AND + ext(CN) + EQ
                    + GraphClient.literal(cn), 1).isEmpty();
        }
        return related(GROUPS + "/" + parent.id() + MEMBER_GROUPS + "?" + SELECT + groupSelect()).stream()
                .anyMatch(g -> k.id().equals(text(g, ext(EXT_ACCOUNT_LEVEL))) && cn.equalsIgnoreCase(text(g, ext(CN))));
    }

    private void addMember(final String groupId, final String memberId) {
        for (int attempt = 1; ; attempt++) {
            try {
                graph.post(GROUPS + "/" + groupId + MEMBERS + REF,
                        Map.of(GRAPH_ODATA_ID, entra.graphUrl() + DIRECTORY_OBJECTS + memberId));
                return;
            } catch (final GraphException e) {
                if (e.status() != 404 || attempt == WRITE_SETTLE_ATTEMPTS) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    // ---- changes --------------------------------------------------------------------

    private void apply(final Loaded e, final Map<String, List<String>> changes) {
        final Map<String, Object> patch = new LinkedHashMap<>();
        if (e.kind().person()) {
            userFields(patch, changes, true);
            if (changes.containsKey(ACME_ACCOUNT_DN)) {
                grant(e.id(), e.attrs().getOrDefault(ACME_ACCOUNT_DN, List.of()), changes.get(ACME_ACCOUNT_DN));
            }
            if (changes.containsKey(ACME_FEATURE_DN)) {
                assign(e.id(), e.assignments(), changes.get(ACME_FEATURE_DN));
            }
            if (!patch.isEmpty()) {
                graph.patch(USERS + "/" + e.id(), patch);
            }
            return;
        }
        changes.forEach((attr, vals) -> {
            final String v = vals.isEmpty() ? null : vals.getFirst();
            if (DISPLAY_NAME.equals(attr)) {
                patch.put(GRAPH_DISPLAY_NAME, v == null ? first(e.attrs(), CN) : v);
            } else if (DESCRIPTION.equals(attr)) {
                patch.put(GRAPH_DESCRIPTION, v);
            } else if (GROUP_EXTENSIONS.contains(attr)) {
                patch.put(ext(attr), v);
            }
        });
        if (!patch.isEmpty()) {
            graph.patch(GROUPS + "/" + e.id(), patch);
        }
    }

    /** Makes the person a member of exactly the wanted account groups (among the ones they had). */
    private void grant(final String userId, final List<String> had, final List<String> wanted) {
        for (final String g : wanted) {
            if (!had.contains(g)) {
                requireGroup(g, ACCOUNT_KINDS);
                addMember(g, userId);
            }
        }
        for (final String g : had) {
            if (!wanted.contains(g)) {
                graph.delete(GROUPS + "/" + g + MEMBERS + "/" + userId + REF);
            }
        }
    }

    /** Assigns exactly the app roles the wanted features and permissions stand for. */
    private void assign(final String userId, final Map<String, String> had, final List<String> wanted) {
        final Set<String> want = new LinkedHashSet<>();
        for (final String grant : wanted) {
            final List<Role> rs = rolesFor(grant);
            if (rs.isEmpty()) {
                throw ApiException.badRequest("No such feature or permission: " + grant);
            }
            rs.forEach(r -> want.add(r.id()));
        }
        for (final String roleId : want) {
            if (!had.containsKey(roleId)) {
                graph.post(USERS + "/" + userId + APP_ROLE_ASSIGNMENTS, Map.of(GRAPH_PRINCIPAL_ID, userId,
                        GRAPH_RESOURCE_ID, apiServicePrincipal(), GRAPH_APP_ROLE_ID, roleId));
            }
        }
        had.forEach((roleId, assignmentId) -> {
            if (!want.contains(roleId)) {
                graph.delete(USERS + "/" + userId + APP_ROLE_ASSIGNMENTS + "/" + assignmentId);
            }
        });
    }

    private void requireGroup(final String id, final Set<String> levels) {
        JsonNode g = null;
        for (int attempt = 1; g == null && OBJECT_ID.matcher(id).matches() && attempt <= SETTLE_ATTEMPTS; attempt++) {
            g = getOrNull(GROUPS + "/" + id + "?" + SELECT + groupSelect());
            if (g == null) {
                pause(attempt);
            }
        }
        if (g == null || !levels.contains(text(g, ext(EXT_ACCOUNT_LEVEL)))) {
            throw ApiException.badRequest("No such account: " + id);
        }
    }

    // ---- features (app roles) -------------------------------------------------------

    private List<Role> roles() {
        List<Role> r = roles.get();
        if (r == null) {
            final JsonNode apps = graph.get("/applications?$filter=" + GraphClient.encode("appId eq "
                    + GraphClient.literal(apiAppId())) + "&" + SELECT + GRAPH_APP_ROLES);
            final List<Role> out = new ArrayList<>();
            for (final JsonNode app : apps.path(GRAPH_VALUE)) {
                for (final JsonNode role : app.path(GRAPH_APP_ROLES)) {
                    if (role.path(GRAPH_IS_ENABLED).asBoolean(true)) {
                        final String value = text(role, GRAPH_VALUE);
                        final int dot = value.indexOf(PERMISSION_SEPARATOR);
                        out.add(new Role(text(role, GRAPH_ID), value, dot < 0 ? value : value.substring(0, dot),
                                dot < 0 ? null : value.substring(dot + 1), text(role, GRAPH_DISPLAY_NAME),
                                text(role, GRAPH_DESCRIPTION)));
                    }
                }
            }
            r = List.copyOf(out);
            roles.set(r);
        }
        return r;
    }

    private String apiServicePrincipal() {
        String id = apiServicePrincipal.get();
        if (id == null) {
            final JsonNode sps = graph.get("/servicePrincipals?$filter=" + GraphClient.encode("appId eq "
                    + GraphClient.literal(apiAppId())) + "&" + SELECT + GRAPH_ID);
            id = sps.path(GRAPH_VALUE).path(0).path(GRAPH_ID).asText(null);
            if (id == null) {
                throw new IllegalStateException("acme-insurance-api has no service principal: run entra/setup.sh");
            }
            apiServicePrincipal.set(id);
        }
        return id;
    }

    /** Features as entries (id feature:name), and the permissions of one feature (id: the app role's ID). */
    private List<Loaded> roleEntries(final KindDef k, final String featureId) {
        final List<Loaded> out = new ArrayList<>();
        if (KIND_FEATURE.equals(k.id())) {
            final Map<String, Role> byFeature = new LinkedHashMap<>();
            roles().forEach(r -> byFeature.putIfAbsent(r.feature(), r));
            byFeature.forEach((name, r) -> out.add(roleEntry(k, FEATURE_ID_PREFIX + name, name,
                    r.permission() == null ? r.displayName() : name, r.permission() == null ? r.description() : null,
                    null)));
        } else {
            for (final Role r : roles()) {
                final String parent = FEATURE_ID_PREFIX + r.feature();
                if (r.permission() != null && (featureId == null || featureId.equals(parent))) {
                    out.add(roleEntry(k, r.id(), r.permission(), r.displayName(), r.description(), parent));
                }
            }
        }
        return out;
    }

    private Loaded roleEntry(final KindDef k, final String id, final String cn, final String displayName,
                             final String description, final String parentId) {
        final Map<String, List<String>> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        put(attrs, CN, cn);
        put(attrs, DISPLAY_NAME, displayName);
        put(attrs, DESCRIPTION, description);
        final String parentLabel = parentId == null ? null : parentId.substring(FEATURE_ID_PREFIX.length());
        final String label = parentLabel == null ? cn : parentLabel + PATH_SEPARATOR + cn;
        return new Loaded(k, id, null, attrs, new LinkedHashMap<>(), parentId, parentLabel, label, label,
                new LinkedHashMap<>());
    }

    /** The app roles a grant stands for: every role of a feature (feature:name), or one permission's role. */
    private List<Role> rolesFor(final String grant) {
        if (grant.startsWith(FEATURE_ID_PREFIX)) {
            final String name = grant.substring(FEATURE_ID_PREFIX.length());
            return roles().stream().filter(r -> r.feature().equals(name)).toList();
        }
        return roles().stream().filter(r -> r.id().equals(grant)).toList();
    }

    /** Assigned roles as grants: a feature when every one of its roles is assigned, otherwise each permission. */
    private List<String> featureGrants(final Set<String> roleIds) {
        final List<String> out = new ArrayList<>();
        final Map<String, List<Role>> byFeature = new LinkedHashMap<>();
        roles().forEach(r -> byFeature.computeIfAbsent(r.feature(), f -> new ArrayList<>()).add(r));
        byFeature.forEach((feature, rs) -> {
            final List<Role> held = rs.stream().filter(r -> roleIds.contains(r.id())).toList();
            if (!held.isEmpty() && held.size() == rs.size()) {
                out.add(FEATURE_ID_PREFIX + feature);
            } else {
                held.forEach(r -> out.add(r.id()));
            }
        });
        return out;
    }

    private String roleLabel(final String grant) {
        if (grant.startsWith(FEATURE_ID_PREFIX)) {
            return grant.substring(FEATURE_ID_PREFIX.length());
        }
        return roles().stream().filter(r -> r.id().equals(grant)).findFirst()
                .map(r -> r.feature() + PATH_SEPARATOR + r.permission()).orElse(grant);
    }

    private String apiAppId() {
        return entra.apiAppId().orElseThrow(() -> new IllegalStateException(
                "entra.api-app-id (ENTRA_API_APP_ID) is not set: run entra/setup.sh"));
    }

    // ---- JSON for the app -----------------------------------------------------------

    private Map<String, Object> summary(final Loaded e) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put(JSON_ID, e.id());
        m.put(JSON_DN, e.dn());
        m.put(JSON_RDN, first(e.attrs(), e.kind().rdnAttribute()));
        m.put(JSON_CN, first(e.attrs(), CN));
        m.put(JSON_DISPLAY_NAME, first(e.attrs(), DISPLAY_NAME));
        m.put(JSON_MAIL, first(e.attrs(), MAIL));
        m.put(JSON_DESCRIPTION, first(e.attrs(), DESCRIPTION));
        m.put(JSON_MANAGED_BY, EntryRules.owner(first(e.attrs(), ACME_SOURCE)));
        m.put(JSON_LOCKED, e.node() != null && e.kind().person() && !e.node().path(GRAPH_ACCOUNT_ENABLED)
                .asBoolean(true));
        m.put(JSON_DEACTIVATED, first(e.attrs(), ACME_DEACTIVATED) != null);
        m.put(JSON_UNDERWRITING_COMPANY, first(e.attrs(), ACME_UNDERWRITING_COMPANY_DN) == null ? null
                : withCompanyLabel(e).labels().get(first(e.attrs(), ACME_UNDERWRITING_COMPANY_DN)));
        return m;
    }

    private Map<String, Object> view(final Loaded e) {
        final KindDef k = e.kind();
        final boolean role = KIND_FEATURE.equals(k.id()) || KIND_PERMISSION.equals(k.id());
        final String owner = EntryRules.owner(first(e.attrs(), ACME_SOURCE));
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put(JSON_ID, e.id());
        m.put(JSON_DN, e.dn());
        m.put(JSON_KIND, k.id());
        m.put(JSON_RDN, first(e.attrs(), k.rdnAttribute()));
        m.put(JSON_LABEL, e.label());
        if (k.parentKind() != null) {
            m.put(JSON_PARENT_ID, e.parentId());
            m.put(JSON_PARENT_LABEL, e.parentLabel());
        }
        m.put(JSON_MANAGED_BY, owner);
        m.put(JSON_EDITABLE, role ? List.of() : List.copyOf(editable(k, owner)));
        m.put(JSON_DELETABLE, !role && owner == null);
        m.put(JSON_ATTRIBUTES, e.attrs());
        m.put(JSON_LABELS, e.labels());
        if (k.person()) {
            final boolean locked = !e.node().path(GRAPH_ACCOUNT_ENABLED).asBoolean(true);
            final Map<String, Object> status = new LinkedHashMap<>();
            status.put(JSON_LOCKED, locked);
            status.put(JSON_LOCKED_UNTIL_UNLOCKED, locked);
            // Entra does not say whether a password change is pending.
            status.put(JSON_PASSWORD_RESET, false);
            status.put(JSON_DEACTIVATED, first(e.attrs(), ACME_DEACTIVATED));
            status.put(JSON_PASSWORD_CHANGED, text(e.node(), PASSWORD_CHANGED));
            m.put(JSON_STATUS, status);
        }
        final Map<String, Object> meta = new LinkedHashMap<>();
        meta.put(JSON_CREATED, e.node() == null ? null : text(e.node(), CREATED_DATE_TIME));
        meta.put(JSON_MODIFIED, null);
        meta.put(JSON_MODIFIED_BY, null);
        m.put(JSON_META, meta);
        return m;
    }

    private String label(final Loaded e) {
        if (e.kind().person() || e.parentId() != null || e.kind().parentKind() == null || e.node() == null) {
            return e.label();
        }
        final Loaded parent = parentOf(e.node(), kind(e.kind().parentKind()));
        return parent == null ? e.label() : parent.label() + PATH_SEPARATOR + first(e.attrs(), CN);
    }

    // ---- helpers --------------------------------------------------------------------

    private String ext(final String name) {
        return GRAPH_EXTENSION_PREFIX + apiAppId().replace("-", "") + "_" + name;
    }

    private String userSelect() {
        final List<String> fields = new ArrayList<>(List.of(GRAPH_ID, UPN, BUSINESS_PHONES, GRAPH_ACCOUNT_ENABLED,
                CREATED_DATE_TIME, PASSWORD_CHANGED));
        fields.addAll(USER_PROPERTIES.values());
        USER_EXTENSIONS.forEach(x -> fields.add(ext(x)));
        return String.join(",", new LinkedHashSet<>(fields));
    }

    private String groupSelect() {
        final List<String> fields = new ArrayList<>(List.of(GRAPH_ID, CREATED_DATE_TIME));
        fields.addAll(GROUP_PROPERTIES.values());
        GROUP_EXTENSIONS.forEach(x -> fields.add(ext(x)));
        return String.join(",", fields);
    }

    /** An object ID (an account or a permission) or a feature, feature:name. */
    private static boolean isReference(final String v) {
        return OBJECT_ID.matcher(v).matches() || v.startsWith(FEATURE_ID_PREFIX) && v.length() > FEATURE_ID_PREFIX
                .length();
    }

    private static List<String> searchable(final Loaded e) {
        final List<String> out = new ArrayList<>();
        for (final String a : e.kind().person() ? List.of(UID, CN, MAIL) : List.of(CN, DISPLAY_NAME)) {
            out.addAll(e.attrs().getOrDefault(a, List.of()));
        }
        return out;
    }

    private static String nickname(final String s) {
        return NOT_NICKNAME.matcher(s).replaceAll("_");
    }

    private static String text(final JsonNode n, final String field) {
        final JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : v.asText();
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

    private static void put(final Map<String, List<String>> attrs, final String attr, final List<String> values) {
        if (!values.isEmpty()) {
            attrs.put(attr, List.copyOf(values));
        }
    }

    private static String first(final Map<String, List<String>> attrs, final String attr) {
        return Optional.ofNullable(attrs.get(attr)).filter(v -> !v.isEmpty()).map(List::getFirst).orElse(null);
    }
}
