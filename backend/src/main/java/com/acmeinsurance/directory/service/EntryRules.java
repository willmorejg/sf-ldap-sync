package com.acmeinsurance.directory.service;

import static com.acmeinsurance.common.Constants.JSON_ATTRIBUTES;
import static com.acmeinsurance.common.Constants.POSTAL_CODE;
import static com.acmeinsurance.common.Constants.SOURCE_CSV;
import static com.acmeinsurance.common.Constants.SOURCE_CSV_LEGACY_PREFIX;
import static com.acmeinsurance.common.Constants.SOURCE_MANUAL;
import static com.acmeinsurance.common.Constants.SOURCE_SALESFORCE;
import static com.acmeinsurance.common.Constants.ST;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.acmeinsurance.common.ldap.MailingAddress;
import com.acmeinsurance.common.web.ApiException;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.model.FieldDef;
import com.acmeinsurance.directory.model.FieldType;
import com.acmeinsurance.directory.model.KindDef;

/**
 * The rules both entry stores follow, whatever the directory: which fields a request may set, who owns an entry,
 * what may change on an entry a sync owns, and the shape of a temporary password.
 */
final class EntryRules {

    static final String IS_REQUIRED = " is required";
    /** Audit log actions. */
    static final String ACTION_CREATE = "create";
    static final String ACTION_UPDATE = "update";
    static final String ACTION_DELETE = "delete";
    static final String ACTION_LOCK = "lock";
    static final String ACTION_UNLOCK = "unlock";
    static final String ACTION_PASSWORD_RESET = "password-reset";
    /** Most entries a DN picker offers per kind. */
    static final int LOOKUP_LIMIT = 25;

    private static final String PASSWORD_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final String ACTOR_UNKNOWN = "unknown";
    private static final SecureRandom RANDOM = new SecureRandom();

    private EntryRules() {
    }

    /** The sync that owns an entry with this acmeSource (salesforce or csv), or null for hand-made entries. */
    static String owner(final String source) {
        if (source == null || source.isBlank() || SOURCE_MANUAL.equalsIgnoreCase(source)) {
            return null;
        }
        final String s = source.toLowerCase(Locale.ROOT);
        return s.startsWith(SOURCE_CSV_LEGACY_PREFIX) ? SOURCE_CSV : s;
    }

    static Set<String> editable(final KindDef k, final String owner) {
        if (owner == null) {
            final Set<String> all = new LinkedHashSet<>();
            for (final FieldDef f : k.fields()) {
                if (f.type() != FieldType.READONLY && !f.attribute().equalsIgnoreCase(k.rdnAttribute())) {
                    all.add(f.attribute());
                }
            }
            return all;
        }
        return SOURCE_SALESFORCE.equals(owner) ? k.editableWhenSalesforce() : Set.of();
    }

    static String sourceName(final String owner) {
        if (SOURCE_SALESFORCE.equals(owner)) {
            return "Salesforce";
        }
        return SOURCE_CSV.equals(owner) ? "the CSV feed" : "its source (" + owner + ")";
    }

    /**
     * The form values in a request body, for the kind's editable fields only, trimmed, empties dropped.
     *
     * @param validReference whether a value may stand in a DN field (a DN for LDAP, an object ID for Entra)
     */
    static Map<String, List<String>> values(final KindDef k, final Map<String, Object> body,
                                            final Predicate<String> validReference) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        if (body == null || !(body.get(JSON_ATTRIBUTES) instanceof final Map<?, ?> attrs)) {
            return out;
        }
        for (final Map.Entry<?, ?> a : attrs.entrySet()) {
            final String name = String.valueOf(a.getKey());
            final FieldDef f = k.field(name).orElseThrow(() -> ApiException.badRequest(
                    k.label() + " has no field " + name));
            if (f.type() != FieldType.READONLY) {
                out.put(f.attribute(), fieldValues(f, a.getValue(), validReference));
            }
        }
        normalizeAddress(out);
        return out;
    }

    /** Refuses a create that leaves a required field empty. */
    static void requireFields(final KindDef k, final Map<String, List<String>> values) {
        for (final FieldDef f : k.fields()) {
            if (f.required() && values.getOrDefault(f.attribute(), List.of()).isEmpty()) {
                throw ApiException.badRequest(f.label() + IS_REQUIRED);
            }
        }
    }

    /**
     * State codes in capitals, and ZIP codes as the directory's constraint wants them (12345 or 12345-6789;
     * 123456789 gains its hyphen). Only the attributes given are touched: an update replaces just those.
     */
    private static void normalizeAddress(final Map<String, List<String>> values) {
        if (values.containsKey(ST) && !values.get(ST).isEmpty()) {
            values.put(ST, List.of(MailingAddress.state(values.get(ST).get(0))));
        }
        if (values.containsKey(POSTAL_CODE) && !values.get(POSTAL_CODE).isEmpty()) {
            try {
                values.put(POSTAL_CODE, List.of(MailingAddress.postalCode(values.get(POSTAL_CODE).get(0))));
            } catch (final IllegalArgumentException e) {
                throw ApiException.badRequest(e.getMessage() + ".");
            }
        }
    }

    /** One field's values from the request: one value or a list, trimmed, without empties or repeats. */
    private static List<String> fieldValues(final FieldDef f, final Object given,
                                            final Predicate<String> validReference) {
        final List<String> vals = new ArrayList<>();
        for (final Object o : asCollection(given)) {
            final String v = o == null ? "" : String.valueOf(o).trim();
            if (!v.isEmpty() && !vals.contains(v)) {
                vals.add(v);
            }
        }
        if (!f.multiValued() && vals.size() > 1) {
            throw ApiException.badRequest(f.label() + " takes one value");
        }
        for (final String v : vals) {
            if (f.isDn() && !validReference.test(v)) {
                throw ApiException.badRequest(f.label() + ": not a reference to an entry: " + v);
            }
        }
        return vals;
    }

    private static Collection<?> asCollection(final Object given) {
        if (given instanceof final Collection<?> c) {
            return c;
        }
        return given == null ? List.of() : List.of(given);
    }

    static String single(final List<String> vals, final String attr) {
        if (vals == null || vals.isEmpty()) {
            throw ApiException.badRequest(attr + IS_REQUIRED);
        }
        return vals.getFirst();
    }

    static String fullName(final List<String> given, final List<String> sn) {
        final String g = given == null || given.isEmpty() ? "" : given.getFirst();
        final String s = sn == null || sn.isEmpty() ? "" : sn.getFirst();
        return (g + " " + s).trim();
    }

    /** 4 groups of 4 letters and digits, e.g. Xk7m-Pq3r-Ty8w-Nz2v: easy to read out, 90+ bits. */
    static String temporaryPassword() {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return sb.toString();
    }

    static String actor(final Session session) {
        return session == null || session.username() == null ? ACTOR_UNKNOWN : session.username();
    }
}
