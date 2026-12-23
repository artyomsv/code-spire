package dev.codespire.objectstore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Tries a store with everything that a waiting build needs: write, read and delete one small object under the prefix, then
 * ask for one that does not exist. The last step matters because a lost build must not look like a refused key.
 */
public final class StoreProbe {

    private static final byte[] CONTENT = "spire-test".getBytes(StandardCharsets.US_ASCII);

    private StoreProbe() {
    }

    /** @return why the store cannot be used, or empty when it can */
    public static Optional<StoreFault> run(StoreConnection connection) {
        return run(connection, HostLookup.SYSTEM);
    }

    static Optional<StoreFault> run(StoreConnection connection, HostLookup lookup) {
        try (ObjectStore store = ObjectStore.open(connection, lookup)) {
            return roundTrip(store, newName()).or(() -> askForMissing(store));
        } catch (ObjectStoreException failure) {
            return Optional.of(failure.fault());
        }
    }

    /** The object is deleted also when it could not be read. The first fault is the one that is reported. */
    private static Optional<StoreFault> roundTrip(ObjectStore store, String name) {
        store.put(name, CONTENT);
        Optional<StoreFault> read = readBack(store, name);
        Optional<StoreFault> deleted = delete(store, name);
        return read.or(() -> deleted);
    }

    private static Optional<StoreFault> readBack(ObjectStore store, String name) {
        try {
            boolean same = store.get(name, CONTENT.length).filter(found -> Arrays.equals(found, CONTENT)).isPresent();
            return same ? Optional.empty() : Optional.of(StoreFault.OTHER);
        } catch (ObjectStoreException failure) {
            return Optional.of(failure.fault());
        }
    }

    private static Optional<StoreFault> delete(ObjectStore store, String name) {
        try {
            store.delete(name);
            return Optional.empty();
        } catch (ObjectStoreException failure) {
            return Optional.of(failure.fault());
        }
    }

    private static Optional<StoreFault> askForMissing(ObjectStore store) {
        try {
            OptionalLong found = store.size(newName());
            return found.isEmpty() ? Optional.empty() : Optional.of(StoreFault.OTHER);
        } catch (ObjectStoreException failure) {
            return Optional.of(failure.fault() == StoreFault.ACCESS_DENIED
                    ? StoreFault.CANNOT_TELL_MISSING : failure.fault());
        }
    }

    private static String newName() {
        return "spire-test-" + UUID.randomUUID();
    }
}
