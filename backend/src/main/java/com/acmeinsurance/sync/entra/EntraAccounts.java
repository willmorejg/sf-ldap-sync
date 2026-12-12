package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.KIND_AGENCY;
import static com.acmeinsurance.common.Constants.KIND_AGREEMENT;
import static com.acmeinsurance.common.Constants.KIND_BOOK;
import static com.acmeinsurance.common.Constants.KIND_UNDERWRITING_COMPANY;
import static com.acmeinsurance.common.graph.EntraObjects.EQ;
import static com.acmeinsurance.common.graph.EntraObjects.GRAPH_DISPLAY_NAME;
import static com.acmeinsurance.common.graph.EntraObjects.GROUPS;
import static com.acmeinsurance.common.graph.EntraObjects.MEMBER_GROUPS;
import static com.acmeinsurance.common.graph.EntraObjects.SELECT;
import static com.acmeinsurance.common.graph.EntraObjects.text;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.graph.GraphException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * The agencies, agreements and books in Entra, as one run sees them: security groups, an agreement a member of its
 * agency and a book of its agreement. Read once, then kept up to date as the run writes.
 */
final class EntraAccounts {

    /** Levels in parent-to-child order. */
    private static final List<String> LEVELS = List.of(KIND_AGENCY, KIND_AGREEMENT, KIND_BOOK);

    /** One account's group. */
    static final class Account {
        private final String id;
        private final String level;
        private final Map<String, List<String>> attrs;
        private final Set<String> parents = new LinkedHashSet<>();
        private final Set<String> children = new LinkedHashSet<>();

        private Account(final String id, final String level, final Map<String, List<String>> attrs) {
            this.id = id;
            this.level = level;
            this.attrs = attrs;
        }

        String id() {
            return id;
        }

        String level() {
            return level;
        }

        String value(final String attr) {
            final List<String> v = attrs.get(attr);
            return v == null || v.isEmpty() ? null : v.getFirst();
        }

        boolean hasChildren() {
            return !children.isEmpty();
        }

        /** Its number and its ID, for messages. */
        String label() {
            return level + " " + value(CN) + " (" + id + ")";
        }
    }

    private final EntraObjects objects;
    private final EntraTenant tenant;
    private final EntraWrites writes;
    private final RecentGroups recent;
    private final Map<String, Account> byId = new LinkedHashMap<>();

    EntraAccounts(final EntraObjects objects, final EntraTenant tenant, final EntraWrites writes,
                  final RecentGroups recent) {
        this.objects = objects;
        this.tenant = tenant;
        this.writes = writes;
        this.recent = recent;
    }

    /** Reads every agency, agreement and book, and which is below which. */
    void read() {
        for (final String level : LEVELS) {
            ofLevel(level).forEach(this::remember);
        }
        for (final String id : recent.ids()) {
            if (!byId.containsKey(id)) {
                final JsonNode g = objects.getWhenThere(GROUPS + "/" + id + "?" + SELECT + objects.groupSelect());
                if (g == null) {
                    recent.remove(id); // deleted behind the sync's back
                } else {
                    remember(g);
                }
            }
        }
        for (final Account parent : List.copyOf(byId.values())) {
            if (!KIND_BOOK.equals(parent.level)) {
                for (final JsonNode child : objects.related(GROUPS + "/" + parent.id + MEMBER_GROUPS + "?" + SELECT
                        + GRAPH_ID, Integer.MAX_VALUE)) {
                    link(parent, text(child, GRAPH_ID));
                }
            }
        }
    }

    /** Underwriting companies by name (lower case); they are maintained by hand, the sync only reads them. */
    Map<String, String> underwritingCompanies() {
        final Map<String, String> out = new HashMap<>();
        for (final JsonNode g : ofLevel(KIND_UNDERWRITING_COMPANY)) {
            final String cn = text(g, tenant.ext(CN));
            if (cn != null) {
                out.put(cn.toLowerCase(Locale.ROOT), text(g, GRAPH_ID));
            }
        }
        return out;
    }

    Collection<Account> all() {
        return List.copyOf(byId.values());
    }

    Account bySalesforceId(final String sfId) {
        return byId.values().stream().filter(a -> sfId.equals(a.value(ACME_SALESFORCE_ID))).findFirst().orElse(null);
    }

    /** The other accounts of this level and number under the same parent (null for agencies). */
    List<Account> at(final String level, final String cn, final String parentId, final String exceptId) {
        return byId.values().stream().filter(a -> !a.id.equals(exceptId) && a.level.equals(level)
                && cn.equalsIgnoreCase(a.value(CN))
                && (parentId == null || a.parents.contains(parentId))).toList();
    }

    Account create(final String level, final String cn, final String parentId, final String displayName,
                   final Map<String, List<String>> values) {
        final Map<String, Object> g = objects.newGroup(level, cn, values.get(ACME_SOURCE).getFirst(), displayName);
        final Map<String, List<String>> attrs = new HashMap<>(values);
        attrs.put(CN, List.of(cn));
        attrs.put(DISPLAY_NAME, List.of(displayName == null ? cn : displayName));
        values.forEach((attr, v) -> g.put(tenant.ext(attr), v.getFirst()));
        final String id = writes.createGroup(level + " " + cn, g);
        if (parentId != null) {
            try {
                writes.addMember(parentId, id);
            } catch (final GraphException e) {
                // Without its parent the group is not an agreement or book of anything: take it back.
                writes.deleteGroup(id);
                throw e;
            }
        }
        recent.add(id);
        final Account a = new Account(id, level, attrs);
        byId.put(id, a);
        if (parentId != null) {
            link(byId.get(parentId), id);
        }
        return a;
    }

    /** Whether the account is under this parent and no other (always true for agencies). */
    static boolean isUnder(final Account a, final String parentId) {
        return parentId == null || a.parents.equals(Set.of(parentId));
    }

    /**
     * Puts an account under its parent, then takes it out of any other.
     *
     * @return whether it was somewhere else before
     */
    boolean move(final Account a, final String parentId) {
        final List<String> others = a.parents.stream().filter(x -> !x.equals(parentId)).toList();
        if (!a.parents.contains(parentId)) {
            writes.addMember(parentId, a.id);
            link(byId.get(parentId), a.id);
        }
        for (final String other : others) {
            writes.removeMember(other, a.id);
            a.parents.remove(other);
            byId.get(other).children.remove(a.id);
        }
        return !others.isEmpty();
    }

    /** Changes attributes; an empty list removes one. */
    void change(final Account a, final Map<String, List<String>> changes) {
        final Map<String, Object> patch = new LinkedHashMap<>();
        changes.forEach((attr, v) -> {
            final String value = v.isEmpty() ? null : v.getFirst();
            if (DISPLAY_NAME.equals(attr)) {
                patch.put(GRAPH_DISPLAY_NAME, value);
            } else {
                patch.put(tenant.ext(attr), value);
            }
        });
        writes.patchGroup(a.id, patch);
        a.attrs.putAll(changes);
    }

    /** Deletes the account's group; Entra then drops everyone's membership of it, so the grants are gone too. */
    void delete(final Account a) {
        writes.deleteGroup(a.id);
        if (!writes.isDryRun()) {
            recent.remove(a.id);
        }
        byId.remove(a.id);
        byId.values().forEach(x -> {
            x.children.remove(a.id);
            x.parents.remove(a.id);
        });
    }

    private List<JsonNode> ofLevel(final String level) {
        return objects.findGroups(tenant.ext(EXT_ACCOUNT_LEVEL) + EQ + GraphClient.literal(level), Integer.MAX_VALUE);
    }

    private void remember(final JsonNode g) {
        final String id = text(g, GRAPH_ID);
        byId.put(id, new Account(id, text(g, tenant.ext(EXT_ACCOUNT_LEVEL)),
                new HashMap<>(objects.groupAttributes(g))));
    }

    private void link(final Account parent, final String childId) {
        parent.children.add(childId);
        final Account child = byId.get(childId);
        if (child != null) {
            child.parents.add(parent.id);
        }
    }

    /** Accounts with the deepest first, so children go before their parents. */
    static List<Account> deepestFirst(final Collection<Account> accounts) {
        final List<Account> out = new ArrayList<>(accounts);
        out.sort((a, b) -> Integer.compare(LEVELS.indexOf(b.level), LEVELS.indexOf(a.level)));
        return out;
    }
}
