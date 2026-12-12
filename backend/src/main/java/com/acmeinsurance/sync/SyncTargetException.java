package com.acmeinsurance.sync;

import java.io.Serial;

/** The directory refused a change, or could not be read. The message is fit for the sync report. */
public final class SyncTargetException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public SyncTargetException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
