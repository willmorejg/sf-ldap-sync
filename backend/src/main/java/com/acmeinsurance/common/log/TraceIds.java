package com.acmeinsurance.common.log;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trace IDs in the W3C Trace Context form: 32 lower-case hex digits. A caller's ID is kept when it sends a valid
 * {@code traceparent} header, so one ID follows a request across apps (insure-ldap-sample sends one when it calls
 * the token service); anything else gets a new random ID.
 */
public final class TraceIds {

    /** version 00, trace-id, parent-id, flags. */
    private static final Pattern TRACEPARENT = Pattern.compile("00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}");
    private static final String INVALID = "0".repeat(32);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int BYTES = 16;

    private TraceIds() {
    }

    /** The trace ID of a request with this traceparent header (may be null). */
    public static String from(final String traceparent) {
        if (traceparent != null) {
            final Matcher m = TRACEPARENT.matcher(traceparent.trim());
            if (m.matches() && !INVALID.equals(m.group(1))) {
                return m.group(1);
            }
        }
        return generate();
    }

    public static String generate() {
        return hex(BYTES);
    }

    private static String hex(final int bytes) {
        final byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
