package com.acmeinsurance.common.graph;

import java.io.Serial;

/**
 * Microsoft Graph refused a request, or could not be reached (status 0). The API answers with the same status for
 * 400, 403, 404 and 409, and 502 for anything else (common/web/ApiErrors).
 */
public final class GraphException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;

    public GraphException(final int status, final String code, final String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public GraphException(final String message, final Throwable cause) {
        super(message, cause);
        this.status = 0;
        this.code = null;
    }

    /** The HTTP status Graph answered with; 0 when there was no answer. */
    public int status() {
        return status;
    }

    /** Graph's error code, for example Request_ResourceNotFound; may be null. */
    public String code() {
        return code;
    }
}
