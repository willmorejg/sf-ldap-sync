package com.acmeinsurance.sync.entra;

import static com.acmeinsurance.common.Constants.ACME_SALESFORCE_ID;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.EXT_ACCOUNT_LEVEL;
import static com.acmeinsurance.common.Constants.GRAPH_ID;
import static com.acmeinsurance.common.Constants.KIND_CLIENT;
import static com.acmeinsurance.common.Constants.REF_CLIENT_PREFIX;
import static com.acmeinsurance.common.Constants.REF_SALESFORCE_PREFIX;
import static com.acmeinsurance.common.graph.EntraObjects.AND;
import static com.acmeinsurance.common.graph.EntraObjects.EQ;
import static com.acmeinsurance.common.graph.EntraObjects.GROUPS;
import static com.acmeinsurance.common.graph.EntraObjects.SELECT;
import static com.acmeinsurance.common.graph.EntraObjects.text;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.acmeinsurance.common.graph.EntraObjects;
import com.acmeinsurance.common.graph.EntraTenant;
import com.acmeinsurance.common.graph.GraphClient;
import com.acmeinsurance.common.graph.GraphException;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.sync.SyncTarget;
import com.acmeinsurance.sync.SyncTargetException;
import com.acmeinsurance.sync.core.CsvRowMapper;
import com.acmeinsurance.sync.core.FeatureRef;
import com.acmeinsurance.sync.core.PersonSpec;
import com.acmeinsurance.sync.core.SalesforceIds;
import com.fasterxml.jackson.databind.JsonNode;

/** One CSV file's people in Entra: users, with their feature references as app roles and accounts as groups. */
final class EntraCsvFeed implements SyncTarget.PeopleFeed {

    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final String ACCOUNT = "account ";
    /** Searches for an account: one made moments ago can be missing from the first. */
    private static final int FIND_ATTEMPTS = 4;

    private final EntraObjects objects;
    private final EntraTenant tenant;
    private final EntraPeople people;
    /** Account reference to group ID, for the references this file has used so far. */
    private final Map<String, String> accounts = new HashMap<>();
    /** Searches that found nothing in this file, so a reference used on every row is not waited for each time. */
    private final Set<String> notFound = new HashSet<>();

    EntraCsvFeed(final EntraObjects objects, final EntraTenant tenant, final EntraPeople people) {
        this.objects = objects;
        this.tenant = tenant;
        this.people = people;
    }

    @Override
    public void write(final CsvRowMapper.Row row) {
        try {
            PersonSpec spec = row.spec();
            if (row.featureRefs() != null) {
                spec = spec.withFeatureDns(roles(row.featureRefs()));
            }
            if (row.accountRefs() != null) {
                final Set<String> groups = new LinkedHashSet<>();
                row.accountRefs().forEach(ref -> groups.add(accounts.computeIfAbsent(ref, this::group)));
                spec = spec.withAccountDns(groups);
            }
            people.upsert(spec);
        } catch (final GraphException | ApiException e) {
            throw new SyncTargetException(e.getMessage(), e);
        }
    }

    /** The app roles the feature references stand for: a feature is all of its permissions. */
    private Set<String> roles(final Set<String> refs) {
        final Set<String> ids = new LinkedHashSet<>();
        for (final String ref : refs) {
            if (ref.contains("=")) {
                throw new IllegalArgumentException("feature reference '" + ref
                        + "' is a DN, which Entra does not have; use feature or feature/permission");
            }
            final FeatureRef f = FeatureRef.parse(ref);
            final List<EntraTenant.Role> roles = tenant.roles(f.feature(), f.permission());
            if (roles.isEmpty()) {
                throw new IllegalArgumentException("no such feature or permission: " + ref);
            }
            roles.forEach(x -> ids.add(x.id()));
        }
        return ids;
    }

    /**
     * The group of an account reference: {@code sf:<Salesforce ID>} for an agency, agreement or book,
     * {@code client:<client ID>}, or the group's object ID.
     */
    private String group(final String ref) {
        final JsonNode g;
        if (ref.startsWith(REF_SALESFORCE_PREFIX)) {
            final String id = ref.substring(REF_SALESFORCE_PREFIX.length()).trim();
            g = SalesforceIds.isValid(id) ? find(tenant.ext(ACME_SALESFORCE_ID) + EQ
                    + GraphClient.literal(SalesforceIds.to18(id))) : null;
        } else if (ref.startsWith(REF_CLIENT_PREFIX)) {
            g = find(tenant.ext(EXT_ACCOUNT_LEVEL) + EQ + GraphClient.literal(KIND_CLIENT) + AND + tenant.ext(CN) + EQ
                    + GraphClient.literal(ref.substring(REF_CLIENT_PREFIX.length()).trim()));
        } else if (OBJECT_ID.matcher(ref).matches()) {
            g = objects.getOrNull(GROUPS + "/" + ref + "?" + SELECT + objects.groupSelect());
        } else {
            throw new IllegalArgumentException("account reference '" + ref
                    + "' must be sf:<id>, client:<id> or a group's object ID");
        }
        if (g == null || !EntraSyncTarget.ACCOUNT_LEVELS.contains(text(g, tenant.ext(EXT_ACCOUNT_LEVEL)))) {
            throw new IllegalArgumentException(ACCOUNT + ref + " is not in the directory");
        }
        return text(g, GRAPH_ID);
    }

    private JsonNode find(final String filter) {
        final int attempts = notFound.contains(filter) ? 1 : FIND_ATTEMPTS;
        for (int attempt = 1; ; attempt++) {
            final List<JsonNode> found = objects.findGroups(filter, 1);
            if (!found.isEmpty()) {
                return found.getFirst();
            }
            if (attempt == attempts) {
                notFound.add(filter);
                return null;
            }
            EntraObjects.pause(attempt);
        }
    }
}
