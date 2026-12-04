package com.acmeinsurance.common.ldap;

import static com.acmeinsurance.common.Constants.ACME_ADDRESS_LINE2;
import static com.acmeinsurance.common.Constants.L;
import static com.acmeinsurance.common.Constants.POSTAL_CODE;
import static com.acmeinsurance.common.Constants.ST;
import static com.acmeinsurance.common.Constants.STREET;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A person's mailing address in the directory: street (line 1), acmeAddressLine2, l (city), st (state) and
 * postalCode (ZIP or ZIP+4), one value each. The constraint overlay accepts only 12345 or 12345-6789 under
 * ou=people; the sync and InsureDirectory bring other spellings to that form first.
 */
public final class MailingAddress {

    /** The address attributes, in reading order. */
    public static final List<String> ATTRIBUTES = List.of(STREET, ACME_ADDRESS_LINE2, L, ST, POSTAL_CODE);
    /** Five digits, optionally four more, with or without a hyphen (and spaces around it). */
    private static final Pattern ZIP = Pattern.compile("(\\d{5})(?:\\s*-?\\s*(\\d{4}))?");
    private static final Pattern STATE_CODE = Pattern.compile("[A-Za-z]{2}");
    private static final Pattern LINE_BREAK = Pattern.compile("\\R+");
    private static final String LINE_JOIN = ", ";

    private MailingAddress() {
    }

    /**
     * A ZIP code as the directory holds it: 12345 or 12345-6789 (123456789 gains its hyphen); null for blank.
     *
     * @throws IllegalArgumentException when it is not a ZIP or ZIP+4 code
     */
    public static String postalCode(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final Matcher m = ZIP.matcher(raw.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("ZIP code must be 12345 or 12345-6789, not '" + raw.trim() + "'");
        }
        return m.group(2) == null ? m.group(1) : m.group(1) + "-" + m.group(2);
    }

    /** A two-letter state code in capitals (oh becomes OH); anything else trimmed; null for blank. */
    public static String state(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final String s = raw.trim();
        return STATE_CODE.matcher(s).matches() ? s.toUpperCase(Locale.ROOT) : s;
    }

    /**
     * A multi-line street (Salesforce's Street is a text area) as line 1 and line 2: the first line, then the
     * rest joined with ", ". Line 2 is null when there is only one line; both are null for blank.
     */
    public static String[] lines(final String street) {
        if (street == null || street.isBlank()) {
            return new String[] {null, null};
        }
        final List<String> parts = new ArrayList<>();
        for (final String p : LINE_BREAK.split(street.trim())) {
            if (!p.isBlank()) {
                parts.add(p.trim());
            }
        }
        return new String[] {parts.get(0), parts.size() > 1 ? String.join(LINE_JOIN, parts.subList(1, parts.size()))
                : null};
    }

    /**
     * Brings the address attributes present in a source's attribute map to the directory's form, in place: one
     * value each, a two-line street split into street and acmeAddressLine2 (when line 2 is not given apart),
     * state codes in capitals, and ZIP codes as 12345 or 12345-6789. An empty list still removes the attribute.
     *
     * @throws IllegalArgumentException for a ZIP code that is not one
     */
    public static void normalize(final Map<String, List<String>> attrs) {
        if (attrs.containsKey(STREET)) {
            final String[] lines = lines(first(attrs.get(STREET)));
            attrs.put(STREET, listOf(lines[0]));
            if (!attrs.containsKey(ACME_ADDRESS_LINE2) || lines[1] != null) {
                attrs.put(ACME_ADDRESS_LINE2, listOf(lines[1]));
            }
        }
        if (attrs.containsKey(ACME_ADDRESS_LINE2)) {
            attrs.put(ACME_ADDRESS_LINE2, listOf(trimToNull(first(attrs.get(ACME_ADDRESS_LINE2)))));
        }
        if (attrs.containsKey(L)) {
            attrs.put(L, listOf(trimToNull(first(attrs.get(L)))));
        }
        if (attrs.containsKey(ST)) {
            attrs.put(ST, listOf(state(first(attrs.get(ST)))));
        }
        if (attrs.containsKey(POSTAL_CODE)) {
            attrs.put(POSTAL_CODE, listOf(postalCode(first(attrs.get(POSTAL_CODE)))));
        }
    }

    private static String first(final List<String> values) {
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String trimToNull(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static List<String> listOf(final String v) {
        return v == null ? List.of() : List.of(v);
    }
}
