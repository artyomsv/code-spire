package dev.codespire.publisher;

import java.io.IOException;

/**
 * The object store did not do what was asked, and it did not say that the object is missing. It holds a fixed word for
 * the cause and no more: the text of a client's failure can hold the signed link, so that failure is not even the cause.
 */
final class StoreUnavailableException extends IOException {

    private static final long serialVersionUID = 1L;

    static final String NO_TIME = "no_time";
    static final String UNREACHABLE = "unreachable";
    /** The link leads to an address that must not be called, so nothing was sent ({@link StoreRoute}). */
    static final String ADDRESS_REFUSED = "address_refused";
    static final String TLS = "tls";
    static final String ACCESS_DENIED = "access_denied";
    static final String NOT_FOUND = "not_found";
    static final String WRONG_SIZE = "wrong_size";
    static final String NOT_DECRYPTED = "not_decrypted";
    static final String NOT_WRITTEN = "not_written";
    static final String OTHER = "other";

    private final String why;

    StoreUnavailableException(String why) {
        super("the finished build could not be moved to or from the build store: " + why);
        this.why = why;
    }

    /** One of the names above. */
    String why() {
        return why;
    }
}
