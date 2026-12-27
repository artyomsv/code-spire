package dev.codespire.objectstore;

import java.net.UnknownHostException;

/** A name leads to an address that must not be called. The type is what the HTTP client's resolver may throw. */
final class ForbiddenAddressException extends UnknownHostException {

    private static final long serialVersionUID = 1L;

    ForbiddenAddressException() {
        super("the name leads to an address that must not be called");
    }
}
