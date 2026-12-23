package dev.codespire.objectstore;

import java.util.Objects;

/** Where the store is, and the keys that open it. */
public record StoreConnection(StoreLocation location, StoreKeys keys) {

    public StoreConnection {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(keys, "keys");
    }
}
