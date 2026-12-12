package com.acmeinsurance.sync.core;

import static com.acmeinsurance.common.Constants.SOURCE_CSV;
import static com.acmeinsurance.common.Constants.SOURCE_CSV_LEGACY_PREFIX;
import static com.acmeinsurance.common.Constants.SOURCE_MANUAL;

import java.util.Locale;

/** Who may change an entry: only the source named in its acmeSource. */
public final class Ownership {

    private Ownership() {
    }

    /**
     * Whether {@code source} owns an entry marked {@code owner}. The CSV feeds used
     * to write csv-internal, csv-members and csv-other; "csv" owns those too and
     * rewrites them on the next update.
     */
    public static boolean owns(final String source, final String owner) {
        if (owner == null) {
            return false;
        }
        return source.equalsIgnoreCase(owner)
                || SOURCE_CSV.equalsIgnoreCase(source)
                        && owner.toLowerCase(Locale.ROOT).startsWith(SOURCE_CSV_LEGACY_PREFIX);
    }

    /** Whether an entry was made by hand: no acmeSource, or marked manual. */
    public static boolean byHand(final String owner) {
        return owner == null || SOURCE_MANUAL.equalsIgnoreCase(owner);
    }
}
