package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.ACME_DEACTIVATED;
import static com.acmeinsurance.common.Constants.ACME_POLICY_NUMBER;
import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.ACME_SOURCE;
import static com.acmeinsurance.common.Constants.ACME_USER_TYPE;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.GIVEN_NAME;
import static com.acmeinsurance.common.Constants.GRAPH_ACCOUNT_ENABLED;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.SN;
import static com.acmeinsurance.common.Constants.UID;
import static com.acmeinsurance.common.graph.EntraObjects.AND;
import static com.acmeinsurance.common.graph.EntraObjects.EQ;
import static com.acmeinsurance.common.graph.EntraObjects.IDENTITIES;
import static com.acmeinsurance.common.graph.EntraObjects.MAIL_NICKNAME;
import static com.acmeinsurance.common.graph.EntraObjects.MEMBER_OF_GROUPS;
import static com.acmeinsurance.common.graph.EntraObjects.SELECT;
import static com.acmeinsurance.common.graph.EntraObjects.UPN;
import static com.acmeinsurance.common.graph.EntraObjects.USERS;
import static com.acmeinsurance.common.graph.EntraObjects.text;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_ADOPTED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_CREATED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_DEACTIVATED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_REACTIVATED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_RENAMED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_SKIPPED_INACTIVE;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UNCHANGED;
import static com.acmeinsurance.sync.core.SyncReport.COUNT_UPDATED;
import static com.acmeinsurance.sync.core.SyncReport.key;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.graph.GraphException;
import com.acmeinsurance.sync.core.Ownership;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SyncReport;
import com.acmeinsurance.sync.core.ValueDiff;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Creates, updates and deactivates users for one source, by the rules PersonWriter follows in OpenLDAP: a source
 * changes only users whose acmeSource it owns, inactive people are disabled and never deleted, and grants outside the
 * source's scope are left alone. In a {@link PersonSpec} for Entra, account references are group IDs and feature
 * references app role IDs.
 *
 * <p>It lasts for one run or one file and remembers the users it has read and written. What earlier runs wrote a moment
 * ago comes from {@link RecentPeople}, because Graph can take a while to show a change.
 */
final class EntraPeople {

    /** A property Graph always wants: an empty value from the source leaves the old one. */
    private static final Set<String> REQUIRED = Set.of(CN, SN);
    /** LDAP GeneralizedTime in UTC, as the LDAP target writes acmeDeactivated. */
    private static final DateTimeFormatter GENERALIZED_TIME =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC);

    /**
     * How one source writes people.
     *
     * @param source       value stored in acmeSource: "salesforce" or "csv"
     * @param userType     acmeUserType value: internal, agent, member or other
     * @param grantLevels  kinds of account whose grants this source manages
     * @param pruneGrants  remove grants of those kinds that the source no longer lists
     * @param adoptUnowned take over matching users that were made by hand
     */
    record Profile(String source, String userType, Set<String> grantLevels, boolean pruneGrants,
                   boolean adoptUnowned) {
    }

    /** A user as far as this run knows; kept up to date as it writes. */
    static final class Person {
        private final String id;
        private final String upn;
        private Map<String, List<String>> attrs;
        /** Account group ID to its kind; null until read. */
        private Map<String, String> grants;
        /** App role ID to assignment ID; null until read. */
        private Map<String, String> roles;

        private Person(final String id, final String upn, final Map<String, List<String>> attrs) {
            this.id = id;
            this.upn = upn;
            this.attrs = attrs;
        }

        String id() {
            return id;
        }

        String value(final String attr) {
            final List<String> v = attrs.get(attr);
            return v == null || v.isEmpty() ? null : v.getFirst();
        }
    }

    /** The kind noted for a grant this source added itself, which it manages whatever the account is. */
    private static final String OWN_GRANT = "";

    private record Located(Person person, boolean ok) {
    }

    private final EntraObjects objects;
    private final EntraTenant tenant;
    private final EntraWrites writes;
    private final Profile p;
    private final SyncReport r;
    private final RecentPeople recent;
    private final RecentGroups recentGroups;
    private final Map<String, Person> byUid = new HashMap<>();
    private final Map<String, Person> bySalesforceId = new HashMap<>();
    /** True once every user of the profile's type has been read. */
    private boolean allRead;

    EntraPeople(final EntraObjects objects, final EntraTenant tenant, final EntraWrites writes, final Profile p,
                final RecentPeople recent, final RecentGroups recentGroups, final SyncReport r) {
        this.objects = objects;
        this.tenant = tenant;
        this.writes = writes;
        this.p = p;
        this.recent = recent;
        this.recentGroups = recentGroups;
        this.r = r;
        recent.all().forEach(this::remember);
    }

    /** Reads every user of this type, so a run over all of them does not search for each. */
    void readAll() {
        objects.findUsers(tenant.ext(ACME_USER_TYPE) + EQ + GraphClient.literal(p.userType()), Integer.MAX_VALUE)
                .forEach(this::remember);
        allRead = true;
    }

    /** The users this source owns that carry a Salesforce ID. */
    List<Person> ownedFromSalesforce() {
        return bySalesforceId.values().stream()
                .filter(x -> Ownership.owns(p.source(), x.value(ACME_SOURCE))).toList();
    }

    void upsert(final PersonSpec spec) {
        final Located found = locate(spec);
        if (!found.ok()) {
            return;
        }
        if (found.person() == null) {
            create(spec);
            return;
        }
        try {
            update(found.person(), spec);
        } catch (final GraphException e) {
            if (e.status() == 404) {
                recent.remove(found.person()); // deleted behind the sync's back: look again next time
            }
            throw e;
        }
    }

    /** Disables a user the source no longer lists (nothing happens if they are already deactivated). */
    void deactivate(final Person x) {
        if (x.value(ACME_DEACTIVATED) != null) {
            return;
        }
        final Map<String, List<String>> changes = new LinkedHashMap<>(Map.of(ACME_DEACTIVATED, List.of(now())));
        write(x, changes, new LinkedHashMap<>(Map.of(GRAPH_ACCOUNT_ENABLED, false)));
        count(COUNT_DEACTIVATED);
    }

    // ---- finding ------------------------------------------------------------------

    private Located locate(final PersonSpec spec) {
        if (spec.sfId() != null) {
            final Person bySf = bySalesforceId(spec.sfId());
            if (bySf != null) {
                return checkOwner(bySf, spec);
            }
        }
        final Person x = byUid(spec.uid());
        if (x == null) {
            return new Located(null, true);
        }
        if (!spec.uid().equalsIgnoreCase(x.value(UID))) {
            r.error(spec.uid() + ": the sign-in name " + x.upn + " is already used by "
                    + (x.value(UID) == null ? "someone without a uid" : x.value(UID)));
            return new Located(null, false);
        }
        if (!p.userType().equals(x.value(ACME_USER_TYPE))) {
            r.error(spec.uid() + ": uid is already used by a person of type " + x.value(ACME_USER_TYPE));
            return new Located(null, false);
        }
        final String otherSf = x.value(ACME_SALESFORCE_ID);
        if (spec.sfId() != null && otherSf != null && !otherSf.equals(spec.sfId())) {
            r.error(spec.uid() + ": uid already belongs to Salesforce user " + otherSf + ", not " + spec.sfId());
            return new Located(null, false);
        }
        return checkOwner(x, spec);
    }

    private Person bySalesforceId(final String sfId) {
        final Person known = bySalesforceId.get(sfId);
        if (known != null || allRead) {
            return known;
        }
        return objects.findUsers(tenant.ext(ACME_SALESFORCE_ID) + EQ + GraphClient.literal(sfId) + AND
                + tenant.ext(ACME_USER_TYPE) + EQ + GraphClient.literal(p.userType()), 1).stream()
                .map(this::remember).findFirst().orElse(null);
    }

    /** By uid, then by the sign-in name made from it: searches show a new user later than a read by name does. */
    private Person byUid(final String uid) {
        final Person known = byUid.get(uid.toLowerCase(Locale.ROOT));
        if (known != null) {
            return known;
        }
        final List<JsonNode> found = objects.findUsers(tenant.ext(UID) + EQ + GraphClient.literal(uid), 1);
        if (!found.isEmpty()) {
            return remember(found.getFirst());
        }
        final JsonNode byName = objects.getOrNull(USERS + "/" + GraphClient.encode(objects.signInName(uid)) + "?"
                + SELECT + objects.userSelect());
        return byName == null ? null : remember(byName);
    }

    private Person remember(final JsonNode u) {
        final Person written = recent.get(text(u, GRAPH_ID));
        return written != null ? written
                : remember(new Person(text(u, GRAPH_ID), text(u, UPN), objects.userAttributes(u)));
    }

    private Person remember(final Person x) {
        if (x.value(UID) != null) {
            byUid.put(x.value(UID).toLowerCase(Locale.ROOT), x);
        }
        if (x.value(ACME_SALESFORCE_ID) != null) {
            bySalesforceId.put(x.value(ACME_SALESFORCE_ID), x);
        }
        return x;
    }

    private Located checkOwner(final Person x, final PersonSpec spec) {
        final String owner = x.value(ACME_SOURCE);
        if (Ownership.owns(p.source(), owner)) {
            return new Located(x, true);
        }
        if (Ownership.byHand(owner) && p.adoptUnowned()) {
            count(COUNT_ADOPTED);
            return new Located(x, true);
        }
        r.error(spec.uid() + ": " + x.upn + (Ownership.byHand(owner)
                ? " was created by hand; set sync.safety.adopt-unowned=true to let the sync take it over"
                : " is owned by source '" + owner + "'"));
        return new Located(null, false);
    }

    // ---- writing ------------------------------------------------------------------

    private void create(final PersonSpec spec) {
        if (!spec.active()) {
            count(COUNT_SKIPPED_INACTIVE);
            return;
        }
        final Map<String, List<String>> values = singleValues(spec);
        if (values.getOrDefault(SN, List.of()).isEmpty()) {
            values.put(SN, List.of(spec.uid()));
        }
        if (values.getOrDefault(CN, List.of()).isEmpty()) {
            final String sn = values.get(SN).getFirst();
            final List<String> given = values.getOrDefault(GIVEN_NAME, List.of());
            values.put(CN, List.of(given.isEmpty() ? sn : given.getFirst() + " " + sn));
        }
        values.put(UID, List.of(spec.uid()));
        values.put(ACME_USER_TYPE, List.of(p.userType()));
        values.put(ACME_SOURCE, List.of(p.source()));
        if (spec.sfId() != null) {
            values.put(ACME_SALESFORCE_ID, List.of(spec.sfId()));
        }
        if (spec.policyNumbers() != null) {
            values.put(ACME_POLICY_NUMBER, List.copyOf(spec.policyNumbers()));
        }
        final String mail = first(values, MAIL);
        if (mail == null) {
            r.warn(spec.uid() + ": no email address, so they cannot sign in");
        }
        final String id = writes.createUser(spec.uid(), objects.newUser(spec.uid(), p.userType(), p.source(), values),
                mail);
        values.values().removeIf(List::isEmpty);
        final Person x = new Person(id, objects.signInName(spec.uid()), values);
        x.grants = new LinkedHashMap<>();
        x.roles = Map.of();
        remember(x);
        written(x);
        count(COUNT_CREATED);
        if (spec.accountDns() != null) {
            grantAccounts(x, spec.accountDns());
        }
        if (spec.featureDns() != null) {
            x.roles = writes.assignRoles(id, x.roles, spec.featureDns());
        }
    }

    private void update(final Person x, final PersonSpec spec) {
        final Map<String, List<String>> changes = new LinkedHashMap<>();
        final Map<String, Object> patch = new LinkedHashMap<>();
        boolean changed = false;
        if (!spec.uid().equals(x.value(UID))) {
            changes.put(UID, List.of(spec.uid()));
            patch.put(UPN, objects.signInName(spec.uid()));
            patch.put(MAIL_NICKNAME, EntraObjects.nickname(spec.uid()));
            write(x, changes, patch);
            count(COUNT_RENAMED);
            changes.clear();
            patch.clear();
        }
        change(changes, x, ACME_SOURCE, List.of(p.source()));
        if (spec.sfId() != null) {
            change(changes, x, ACME_SALESFORCE_ID, List.of(spec.sfId()));
        }
        singleValues(spec).forEach((attr, values) -> attribute(changes, x, spec, attr, values));
        if (spec.policyNumbers() != null && !ValueDiff.diff(x.attrs.getOrDefault(ACME_POLICY_NUMBER, List.of()),
                spec.policyNumbers(), v -> true, true, v -> v.trim().toLowerCase(Locale.ROOT)).isEmpty()) {
            changes.put(ACME_POLICY_NUMBER, List.copyOf(spec.policyNumbers()));
        }
        activation(changes, patch, x, spec);
        if (!changes.isEmpty()) {
            write(x, changes, patch);
            changed = true;
        }
        if (spec.accountDns() != null) {
            changed |= grantAccounts(x, spec.accountDns());
        }
        if (spec.featureDns() != null) { // only CSV feeds send these; they own all of a person's feature grants
            if (x.roles == null) {
                x.roles = objects.assignments(x.id);
            }
            if (!x.roles.keySet().equals(spec.featureDns())) {
                x.roles = writes.assignRoles(x.id, x.roles, spec.featureDns());
                written(x);
                changed = true;
            }
        }
        count(changed ? COUNT_UPDATED : COUNT_UNCHANGED);
    }

    private void attribute(final Map<String, List<String>> changes, final Person x, final PersonSpec spec,
                           final String attr, final List<String> values) {
        if (values.isEmpty() && REQUIRED.contains(attr)) {
            return;
        }
        if (values.isEmpty() && MAIL.equals(attr) && x.value(MAIL) != null) {
            r.warn(spec.uid() + ": the source has no email address; Entra keeps " + x.value(MAIL)
                    + ", which they sign in with");
            return;
        }
        change(changes, x, attr, values);
    }

    /** Disable a person the source marks inactive; enable one marked active again. */
    private void activation(final Map<String, List<String>> changes, final Map<String, Object> patch, final Person x,
                            final PersonSpec spec) {
        final boolean deactivated = x.value(ACME_DEACTIVATED) != null;
        if (spec.active() && deactivated) {
            changes.put(ACME_DEACTIVATED, List.of());
            patch.put(GRAPH_ACCOUNT_ENABLED, true);
            count(COUNT_REACTIVATED);
        } else if (!spec.active() && !deactivated) {
            changes.put(ACME_DEACTIVATED, List.of(now()));
            patch.put(GRAPH_ACCOUNT_ENABLED, false);
            count(COUNT_DEACTIVATED);
        }
    }

    /**
     * Sends the changes and remembers them.
     *
     * @param patch Graph properties that are no attribute of ours; the attributes are added to it
     */
    private void write(final Person x, final Map<String, List<String>> changes, final Map<String, Object> patch) {
        objects.userFields(patch, changes, true);
        final String mail = first(changes, MAIL);
        if (mail != null && objects.emailSignIn()) {
            patch.put(IDENTITIES, writes.identities(x.id, mail));
        }
        writes.patchUser(x.id, patch, mail);
        final Map<String, List<String>> now = new HashMap<>(x.attrs);
        now.putAll(changes);
        now.values().removeIf(List::isEmpty);
        x.attrs = now;
        remember(x);
        written(x);
    }

    private void written(final Person x) {
        if (!writes.isDryRun()) {
            recent.add(x);
        }
    }

    /** @return whether a grant was added or removed */
    private boolean grantAccounts(final Person x, final Collection<String> wanted) {
        if (x.grants == null) {
            x.grants = readGrants(x.id);
        }
        x.grants.keySet().removeIf(recentGroups::isDeleted); // the membership went with the group
        final ValueDiff.Diff d = ValueDiff.diff(x.grants.keySet(), wanted,
                g -> OWN_GRANT.equals(x.grants.get(g)) || p.grantLevels().contains(x.grants.get(g)),
                p.pruneGrants(), UnaryOperator.identity());
        for (final String g : d.add()) {
            writes.addMember(g, x.id);
            x.grants.put(g, OWN_GRANT);
        }
        for (final String g : d.remove()) {
            writes.removeMember(g, x.id);
            x.grants.remove(g);
        }
        if (!d.isEmpty()) {
            written(x);
        }
        return !d.isEmpty();
    }

    /** The accounts a person is granted: the groups they are a direct member of. */
    private Map<String, String> readGrants(final String userId) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final JsonNode g : objects.related(USERS + "/" + userId + MEMBER_OF_GROUPS + "?" + SELECT
                + objects.groupSelect())) {
            final String level = text(g, tenant.ext(EXT_ACCOUNT_LEVEL));
            if (level != null) {
                out.put(text(g, GRAPH_ID), level);
            }
        }
        return out;
    }

    /** The source's attributes with one value each: Graph's properties hold no more. */
    private Map<String, List<String>> singleValues(final PersonSpec spec) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        spec.attributes().forEach((attr, values) -> {
            if (values.size() > 1) {
                r.warn(spec.uid() + ": " + attr + " holds one value in Entra; kept the first of " + values.size());
            }
            out.put(attr, values.isEmpty() ? List.of() : List.of(values.getFirst()));
        });
        return out;
    }

    private static void change(final Map<String, List<String>> changes, final Person x, final String attr,
                               final List<String> wanted) {
        final Set<String> have = new HashSet<>(x.attrs.getOrDefault(attr, List.of()));
        if (!have.equals(new LinkedHashSet<>(wanted))) {
            changes.put(attr, new ArrayList<>(wanted));
        }
    }

    private static String first(final Map<String, List<String>> values, final String attr) {
        final List<String> v = values.get(attr);
        return v == null || v.isEmpty() ? null : v.getFirst();
    }

    private static String now() {
        return GENERALIZED_TIME.format(Instant.now());
    }

    private void count(final String outcome) {
        r.inc(key(p.userType(), outcome));
    }
}
