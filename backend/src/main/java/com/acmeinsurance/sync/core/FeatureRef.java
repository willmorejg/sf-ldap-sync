package com.acmeinsurance.sync.core;

import java.util.Arrays;

/**
 * A feature reference in a CSV file: {@code quoting} (a feature: all its permissions) or {@code quoting/read-quotes}
 * (one permission).
 *
 * @param permission null for the whole feature
 */
public record FeatureRef(String feature, String permission) {

    private static final String SEPARATOR = "/";

    /** @throws IllegalArgumentException when it is neither form */
    public static FeatureRef parse(final String ref) {
        final String[] parts = ref.split(SEPARATOR);
        if (parts.length == 0 || parts.length > 2 || Arrays.stream(parts).anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("feature reference '" + ref
                    + "' must be feature, feature/permission or a DN");
        }
        return new FeatureRef(parts[0].trim(), parts.length == 2 ? parts[1].trim() : null);
    }
}
