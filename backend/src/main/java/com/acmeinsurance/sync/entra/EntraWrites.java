package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.graph.EntraObjects.GROUPS;
import static com.acmeinsurance.common.graph.EntraObjects.USERS;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.logging.Logger;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.GraphClient;

/**
 * Every change the sync makes in Entra goes through here, so dry-run mode only has to be handled here: each write is
 * logged (which person or account and which properties, not their values) and not sent. What a dry run would create
 * gets a made-up ID, so the rest of the run can go on.
 */
final class EntraWrites {

    private static final Logger LOG = Logger.getLogger(EntraWrites.class);
    private static final String DRY_ID = "dry-run:";

    private final GraphClient graph;
    private final EntraObjects objects;
    private final boolean dryRun;

    EntraWrites(final GraphClient graph, final EntraObjects objects, final boolean dryRun) {
        this.graph = graph;
        this.objects = objects;
        this.dryRun = dryRun;
        if (dryRun) {
            LOG.warn("DRY RUN: directory writes are logged, not applied");
        }
    }

    /** @return the new user's ID */
    String createUser(final String uid, final Map<String, Object> user, final String mail) {
        if (skip("create user %s: %s", uid, user.keySet())) {
            return DRY_ID + uid;
        }
        return EntraObjects.text(EntraObjects.writeUser(() -> graph.post(USERS, user), mail), GRAPH_ID);
    }

    void patchUser(final String id, final Map<String, Object> changes, final String mail) {
        if (!changes.isEmpty() && !skip("change user %s: %s", id, changes.keySet())) {
            EntraObjects.writeUser(() -> EntraObjects.whenThere(() -> {
                graph.patch(USERS + "/" + id, changes);
                return null;
            }), mail);
        }
    }

    /** The identities a user has, with this sign-in address; nothing for a user a dry run made up. */
    List<Object> identities(final String id, final String mail) {
        return id.startsWith(DRY_ID) ? List.of() : objects.identitiesWith(id, mail);
    }

    /** @return the new group's ID */
    String createGroup(final String label, final Map<String, Object> group) {
        if (skip("create group %s: %s", label, group.keySet())) {
            return DRY_ID + label;
        }
        return EntraObjects.text(graph.post(GROUPS, group), GRAPH_ID);
    }

    void patchGroup(final String id, final Map<String, Object> changes) {
        if (!changes.isEmpty() && !skip("change group %s: %s", id, changes.keySet())) {
            graph.patch(GROUPS + "/" + id, changes);
        }
    }

    void deleteGroup(final String id) {
        if (!skip("delete group %s%s", id, "")) {
            objects.deleteIfThere(GROUPS + "/" + id);
        }
    }

    void addMember(final String groupId, final String memberId) {
        if (!skip("add to group %s: %s", groupId, memberId)) {
            objects.addMember(groupId, memberId);
        }
    }

    void removeMember(final String groupId, final String memberId) {
        if (!skip("remove from group %s: %s", groupId, memberId)) {
            objects.removeMember(groupId, memberId);
        }
    }

    /** @return the roles held afterwards, as {@link EntraObjects#assignRoles} answers */
    Map<String, String> assignRoles(final String userId, final Map<String, String> had, final Set<String> want) {
        if (had.keySet().equals(want) || skip("app roles of user %s: %s", userId, want)) {
            return had;
        }
        return objects.assignRoles(userId, had, want);
    }

    boolean isDryRun() {
        return dryRun;
    }

    private boolean skip(final String format, final String what, final Object detail) {
        if (dryRun) {
            LOG.infof("[dry-run] " + format, what, detail instanceof Collection<?> c ? List.copyOf(c) : detail);
        }
        return dryRun;
    }
}
