package com.acmeinsurance.common.log;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Who made a request. {@code client} is the first address in X-Forwarded-For (or the first for= of an RFC 7239
 * Forwarded header) when a proxy sent one, and the connection's address otherwise; {@code peer} is always the
 * connection's address. Forwarded headers can be forged by anyone who reaches the app directly, so the log shows
 * the peer as well whenever the two differ.
 */
public record ClientAddress(String client, String peer) {

    /** IPv4 or IPv6 digits only: anything else in a header (names, "unknown", injected text) is ignored. */
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f.:]{2,45}");
    private static final String FOR = "for=";
    private static final String UNKNOWN = "unknown";

    public static ClientAddress of(final String forwardedFor, final String forwarded, final String peer) {
        final String p = valid(peer) ? peer : UNKNOWN;
        String client = forwardedFor == null ? null : host(first(forwardedFor));
        if (client == null && forwarded != null) {
            client = forwardedFor(first(forwarded));
        }
        return new ClientAddress(client == null ? p : client, p);
    }

    /** True when the client address came from a forwarded header. */
    public boolean forwarded() {
        return !client.equals(peer);
    }

    private static String first(final String header) {
        final int comma = header.indexOf(',');
        return (comma < 0 ? header : header.substring(0, comma)).trim();
    }

    /** The for= parameter of one Forwarded element, e.g. for="[2001:db8::1]:4711";proto=https. */
    private static String forwardedFor(final String element) {
        for (final String pair : element.split(";")) {
            final String p = pair.trim();
            if (p.toLowerCase(Locale.ROOT).startsWith(FOR)) {
                return host(p.substring(FOR.length()));
            }
        }
        return null;
    }

    /** The address without quotes, IPv6 brackets or port, or null when it is not an IP address. */
    static String host(final String value) {
        String v = value.trim();
        if (v.length() > 1 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.startsWith("[")) {
            final int end = v.indexOf(']');
            v = end < 0 ? v.substring(1) : v.substring(1, end);
        } else if (v.indexOf(':') >= 0 && v.indexOf(':') == v.lastIndexOf(':')) {
            v = v.substring(0, v.indexOf(':')); // IPv4 with a port
        }
        return valid(v) ? v : null;
    }

    private static boolean valid(final String v) {
        return v != null && ADDRESS.matcher(v).matches();
    }
}
