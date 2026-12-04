package com.acmeinsurance.sync.core;

import static com.acmeinsurance.common.Constants.ACME_ADDRESS_LINE2;
import static com.acmeinsurance.common.Constants.CN;
import static com.acmeinsurance.common.Constants.CSV_COLUMN_ACCOUNTS;
import static com.acmeinsurance.common.Constants.CSV_COLUMN_ACTIVE;
import static com.acmeinsurance.common.Constants.CSV_COLUMN_FEATURES;
import static com.acmeinsurance.common.Constants.CSV_COLUMN_POLICY_NUMBERS;
import static com.acmeinsurance.common.Constants.DEPARTMENT_NUMBER;
import static com.acmeinsurance.common.Constants.DISPLAY_NAME;
import static com.acmeinsurance.common.Constants.EMPLOYEE_NUMBER;
import static com.acmeinsurance.common.Constants.GIVEN_NAME;
import static com.acmeinsurance.common.Constants.L;
import static com.acmeinsurance.common.Constants.MAIL;
import static com.acmeinsurance.common.Constants.MOBILE;
import static com.acmeinsurance.common.Constants.POSTAL_CODE;
import static com.acmeinsurance.common.Constants.SN;
import static com.acmeinsurance.common.Constants.ST;
import static com.acmeinsurance.common.Constants.STREET;
import static com.acmeinsurance.common.Constants.TELEPHONE_NUMBER;
import static com.acmeinsurance.common.Constants.TITLE;
import static com.acmeinsurance.common.Constants.UID;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.acmeinsurance.common.ldap.MailingAddress;

/**
 * Maps one CSV row to a {@link PersonSpec}.
 *
 * <p>Column rules: {@code uid} is required. A column that is present replaces
 * the attribute (an empty cell removes it); a column that is absent leaves the
 * attribute untouched. Multiple values are separated with {@code |}. The mailing
 * address columns (street or addressLine1, acmeAddressLine2 or addressLine2, l or
 * city, st or state, postalCode or zip) hold one value each, and a ZIP code that is
 * not 12345 or 12345-6789 (or 123456789) fails the row.
 */
public final class CsvRowMapper {

    /** Multi-valued cells separate their values with "|". */
    private static final String VALUE_SEPARATOR = "\\|";
    /** Accepted spellings of the active column (any case); empty means true. */
    private static final String TRUE = "true";
    private static final String YES = "yes";
    private static final String Y = "y";
    private static final String ONE = "1";
    private static final String FALSE = "false";
    private static final String NO = "no";
    private static final String N = "n";
    private static final String ZERO = "0";

    /** Person attributes a CSV may set, in their canonical LDAP spelling. */
    public static final List<String> ATTRIBUTES = List.of(GIVEN_NAME, SN, CN, MAIL, TELEPHONE_NUMBER,
            MOBILE, TITLE, DISPLAY_NAME, EMPLOYEE_NUMBER, DEPARTMENT_NUMBER,
            STREET, ACME_ADDRESS_LINE2, L, ST, POSTAL_CODE);
    /** Plainer names a CSV may use for the mailing address columns (any case). */
    private static final Map<String, String> ALIASES = Map.of(
            "addressLine1", STREET, "addressLine2", ACME_ADDRESS_LINE2, "city", L, "state", ST, "zip", POSTAL_CODE);
    public static final List<String> CONTROL_COLUMNS = List.of(UID, CSV_COLUMN_ACTIVE, CSV_COLUMN_ACCOUNTS,
            CSV_COLUMN_POLICY_NUMBERS, CSV_COLUMN_FEATURES);

    /**
     * @param accountRefs grant references (sf:ID, client:CN or a full DN) still to be
     *                    resolved; null when the accounts column is absent
     * @param featureRefs feature references (feature, feature/permission or a full DN)
     *                    still to be resolved; null when the features column is absent
     */
    public record Row(PersonSpec spec, Set<String> accountRefs, Set<String> featureRefs) {
    }

    private CsvRowMapper() {
    }

    /**
     * Validates a header and maps each column to its canonical name.
     *
     * @throws IllegalArgumentException for an unknown column or a missing uid column
     */
    public static Map<String, String> canonicalHeader(final Collection<String> header) {
        final Map<String, String> known = new LinkedHashMap<>();
        for (final String name : ATTRIBUTES) {
            known.put(name.toLowerCase(Locale.ROOT), name);
        }
        for (final String name : CONTROL_COLUMNS) {
            known.put(name.toLowerCase(Locale.ROOT), name);
        }
        ALIASES.forEach((alias, name) -> known.put(alias.toLowerCase(Locale.ROOT), name));

        final Map<String, String> out = new LinkedHashMap<>();
        for (final String col : header) {
            final String canonical = known.get(col.trim().toLowerCase(Locale.ROOT));
            if (canonical == null) {
                throw new IllegalArgumentException("Unknown CSV column '" + col + "'. Allowed: "
                        + new LinkedHashSet<>(known.values()) + ", or for the address "
                        + new TreeSet<>(ALIASES.keySet()));
            }
            out.put(col, canonical);
        }
        if (!out.containsValue(UID)) {
            throw new IllegalArgumentException("CSV has no uid column");
        }
        return out;
    }

    /** @param row canonical column name to cell value, for the columns present in the file */
    public static Row map(final Map<String, String> row) {
        final String uid = trimToNull(row.get(UID));
        if (uid == null) {
            throw new IllegalArgumentException("uid is empty");
        }
        final boolean active = !row.containsKey(CSV_COLUMN_ACTIVE) || parseBoolean(row.get(CSV_COLUMN_ACTIVE));
        final Map<String, List<String>> attrs = new LinkedHashMap<>();
        for (final String attr : ATTRIBUTES) {
            if (row.containsKey(attr)) {
                // An address line may contain "|"; each address attribute holds one value, the whole cell.
                attrs.put(attr, MailingAddress.ATTRIBUTES.contains(attr) ? whole(row.get(attr))
                        : List.copyOf(split(row.get(attr))));
            }
        }
        MailingAddress.normalize(attrs); // a bad ZIP code fails the row
        final Set<String> accounts = row.containsKey(CSV_COLUMN_ACCOUNTS) ? split(row.get(CSV_COLUMN_ACCOUNTS)) : null;
        final Set<String> policies = row.containsKey(CSV_COLUMN_POLICY_NUMBERS)
                ? split(row.get(CSV_COLUMN_POLICY_NUMBERS)) : null;
        final Set<String> features = row.containsKey(CSV_COLUMN_FEATURES) ? split(row.get(CSV_COLUMN_FEATURES)) : null;
        return new Row(new PersonSpec(uid, null, active, attrs, null, policies), accounts, features);
    }

    static Set<String> split(final String cell) {
        if (cell == null) {
            return new LinkedHashSet<>();
        }
        return Arrays.stream(cell.split(VALUE_SEPARATOR))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static List<String> whole(final String cell) {
        final String v = trimToNull(cell);
        return v == null ? List.of() : List.of(v);
    }

    static boolean parseBoolean(final String v) {
        final String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "", TRUE, YES, Y, ONE -> true;
            case FALSE, NO, N, ZERO -> false;
            default -> throw new IllegalArgumentException("active must be true or false, not '" + v + "'");
        };
    }

    private static String trimToNull(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
