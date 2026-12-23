package dev.codespire.objectstore;

import java.net.URI;
import java.time.Instant;

/**
 * A link that lets anyone who has it read or write one object until {@code expiresAt}. It is a secret, so
 * {@code toString} leaves the address out.
 */
public record SignedLink(URI uri, Instant expiresAt) {

    @Override
    public String toString() {
        return "SignedLink[uri=***, expiresAt=" + expiresAt + "]";
    }
}
