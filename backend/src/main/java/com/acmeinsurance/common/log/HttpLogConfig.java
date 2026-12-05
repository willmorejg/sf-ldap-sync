package com.acmeinsurance.common.log;

import java.util.List;
import java.util.Optional;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/** The request and response log ({@code http-log.*}); see application.properties. */
@ConfigMapping(prefix = "http-log")
public interface HttpLogConfig {

    /** false: no request or response lines (the log format and other log lines are unchanged). */
    @WithDefault("true")
    boolean enabled();

    /** Path prefixes whose requests are logged; a prefix also matches itself (/api matches /api and /api/me). */
    List<String> paths();

    /** Path prefixes left out even when they are under one of {@link #paths()} (matched the same way). */
    Optional<List<String>> excludePaths();

    /** Longest body logged, in characters, after masking; the rest is cut off. */
    @WithDefault("4096")
    int maxBodyLength();

    /**
     * More names to mask, on top of the built-in ones (password, secret, token and the like). A JSON field, form
     * field or query parameter is masked when its name, lower-cased without - _ or ., contains one of these.
     */
    Optional<List<String>> maskedKeys();
}
