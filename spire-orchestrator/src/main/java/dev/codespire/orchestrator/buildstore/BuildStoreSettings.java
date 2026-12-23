package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.InvalidStoreException;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.orchestrator.buildstore.BuildStoreRows.Setting;
import dev.codespire.orchestrator.buildstore.BuildStoreRows.StoreRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Where finished builds are kept while they wait: on disk, or in one S3-compatible bucket.
 *
 * <p>A place is an address, a bucket and a path. A save of a known place changes its row; a save of a new one adds a row
 * and retires the one before, with its keys, because builds may still be there.
 *
 * <p>A stored key is used only at the address and the bucket it was saved for. Otherwise an admin who cannot read the key
 * could have it sent to a server of their own.
 */
@ApplicationScoped
class BuildStoreSettings {

    private static final String ENTER_KEYS =
            "Enter both keys. The saved keys are used only for the address and the bucket they were saved for.";

    private static final String KEYS_UNREADABLE = "The saved keys cannot be read. Enter both keys again.";

    @Inject
    BuildStoreRows rows;

    @Inject
    BuildStoreCipher cipher;

    /** Somebody saved the setting after it was read. Nothing was changed. */
    static final class StaleSettingException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        StaleSettingException() {
            super("Somebody changed the build storage since you opened this page. Nothing was saved.");
        }
    }

    /**
     * The setting as an admin sees it. It has no field for the secret key.
     *
     * @param keys the readable keys of the selected place; empty on disk, and when they cannot be decrypted
     */
    record Shown(Setting setting, Optional<StoreKeys> keys) {

        @Override
        public String toString() {
            return "Shown[revision=" + setting.revision() + "]";
        }
    }

    Shown shown() {
        Setting setting = rows.setting();
        return new Shown(setting, setting.store().flatMap(this::keysOf));
    }

    @Transactional
    void useDisk(int seenRevision) {
        lockAt(seenRevision);
        rows.select(null);
    }

    /**
     * Keeps builds at this place from now on.
     *
     * @param typed the keys that were typed, or empty to go on with the saved ones
     * @return the id of the place
     */
    @Transactional
    UUID useStore(int seenRevision, StoreLocation location, Optional<StoreKeys> typed) {
        lockAt(seenRevision);
        Optional<StoreRow> known = rows.at(location);
        StoreKeys keys = keysFor(location, typed, known);
        UUID id = known.map(StoreRow::id).orElseGet(UUID::randomUUID);
        StoreRow saved = new StoreRow(id, location, cipher.seal(id, keys));
        if (known.isPresent()) {
            rows.update(saved);
        } else {
            rows.insert(saved);
        }
        rows.select(id);
        return id;
    }

    /** What a test of these values would use: the typed keys, or the saved ones by the same rule as a save. */
    StoreConnection connection(StoreLocation location, Optional<StoreKeys> typed) {
        return new StoreConnection(location, keysFor(location, typed, rows.at(location)));
    }

    private void lockAt(int seenRevision) {
        if (rows.lockRevision() != seenRevision) {
            throw new StaleSettingException();
        }
    }

    /** The row of the same place first; then the selected one, when only the path is another. */
    private StoreKeys keysFor(StoreLocation location, Optional<StoreKeys> typed, Optional<StoreRow> known) {
        if (typed.isPresent()) {
            return typed.orElseThrow();
        }
        StoreRow source = known
                .or(() -> rows.setting().store().filter(selected -> isSameBucket(selected.location(), location)))
                .orElseThrow(() -> new InvalidStoreException(ENTER_KEYS));
        return keysOf(source).orElseThrow(() -> new InvalidStoreException(KEYS_UNREADABLE));
    }

    private Optional<StoreKeys> keysOf(StoreRow store) {
        return cipher.open(store.id(), store.keys());
    }

    private static boolean isSameBucket(StoreLocation one, StoreLocation other) {
        return one.endpoint().equals(other.endpoint()) && one.bucket().equals(other.bucket());
    }
}
