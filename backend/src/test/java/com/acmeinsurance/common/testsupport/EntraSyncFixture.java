package com.acmeinsurance.common.testsupport;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.acmeinsurance.common.graph.EntraConfig;
import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.sync.SyncConfig;
import com.acmeinsurance.sync.entra.EntraSyncTarget;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;

/** The sync's Entra target on a {@link FakeGraph}, and short ways to look at what it wrote. */
public final class EntraSyncFixture implements AutoCloseable {

    /** What our directory extensions are called. */
    public static final String EXT = "extension_" + FakeGraph.API_APP_ID.replace("-", "") + "_";

    public final FakeGraph graph = new FakeGraph();

    /** @param props sync.* properties; the two queries are filled in when missing */
    public static SyncConfig config(final Map<String, String> props) {
        return new SmallRyeConfigBuilder().withMapping(SyncConfig.class)
                .withSources(new PropertiesConfigSource(props, "test", 500),
                        new PropertiesConfigSource(Map.of("sync.accounts.soql", "x", "sync.agents.soql", "x"),
                                "defaults", 100))
                .build().getConfigMapping(SyncConfig.class);
    }

    public EntraSyncTarget target(final SyncConfig cfg) {
        final EntraConfig entra = new TestEntraConfig(graph);
        final GraphClient client = new GraphClient(new GraphClient.Settings(graph.tokenUrl(), graph.graphUrl(),
                entra.graphScope(), FakeGraph.CLIENT_ID, FakeGraph.CLIENT_SECRET), new ObjectMapper());
        final EntraTenant tenant = new EntraTenant(client, entra);
        return new EntraSyncTarget(cfg, client, new EntraObjects(client, entra, tenant), tenant);
    }

    /** A group's ID by its account number; null when there is none. */
    public String group(final String cn) {
        final var g = graph.groupWith(EXT + "cn", cn);
        return g == null ? null : g.path("id").asText();
    }

    /** A user's ID by uid; null when there is none. */
    public String user(final String uid) {
        final var u = graph.userWith(EXT + "uid", uid);
        return u == null ? null : u.path("id").asText();
    }

    /** A user's property or extension as text; null when it is not set. */
    public String value(final String uid, final String property) {
        return graph.user(user(uid)).path(property).asText(null);
    }

    /** The account numbers, of those given, whose groups hold this member directly. */
    public Set<String> memberOf(final String memberId, final String... cns) {
        final Set<String> out = new TreeSet<>();
        for (final String cn : cns) {
            if (group(cn) != null && graph.membersOf(group(cn)).contains(memberId)) {
                out.add(cn);
            }
        }
        return out;
    }

    /** A hand-made account, at the top level. */
    public String handMade(final String level, final String cn) {
        return graph.putGroup(Map.of("displayName", cn, EXT + "cn", cn, EXT + "acmeAccountLevel", level,
                EXT + "acmeSource", "manual"));
    }

    @Override
    public void close() {
        graph.close();
    }
}
