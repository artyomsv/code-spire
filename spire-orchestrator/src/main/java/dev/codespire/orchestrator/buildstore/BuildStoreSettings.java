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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The place that an admin selected for finished builds that wait: disk, or one S3-compatible bucket.
 *
 * <p>A place is an address, a bucket and a path. A save of a known place changes its row; a save of a new one adds a row
 * and retires the one before, with its keys, because builds may still be there.
 *
 * <p>A stored key is used only for the address, the bucket and the path style it was saved for. These three decide which
 * host is called. Otherwise an admin who cannot read the key could have it sent to a server of their own.
 *
 * <p>A run worker on Kubernetes puts each finished build in the selected place and then frees its disk, so the place has the
 * only copy. One on Docker keeps every build on its disk.
 */
@ApplicationScoped
class BuildStoreSettings {

    private static final String ENTER_KEYS =
            "Enter both keys. Saved keys are used only for the address, the bucket and the path style they were saved for.";

    private static final String KEYS_UNREADABLE = "The saved keys cannot be read. Enter both keys again.";

    @Inject
    BuildStoreRows rows;

    @Inject
    BuildStoreCipher cipher;

    @Inject
    BuildStoreUse use;

    /** The place is selected, or builds still need it. Nothing was changed. */
    static final class StoreInUseException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        StoreInUseException(String message) {
            super(message);
        }
    }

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
     * @param selected the place, or null for disk
     * @param earlier  the places that were selected before
     */
    record Shown(int revision, ShownPlace selected, List<ShownPlace> earlier) {
    }

    /**
     * @param accessKey null when the keys cannot be decrypted
     * @param use       which builds need this place
     */
    record ShownPlace(UUID id, StoreLocation location, String accessKey, BuildStoreUse.Use use) {

        @Override
        public String toString() {
            return "ShownPlace[id=" + id + "]";
        }
    }

    /**
     * What the form asks for.
     *
     * @param seenRevision the revision that was read; null is allowed only for a test with typed keys
     * @param typedKeys    null to use the saved ones
     */
    record StoreRequest(Integer seenRevision, StoreLocation location, StoreKeys typedKeys) {
    }

    Shown shown() {
        Setting setting = rows.setting();
        Map<UUID, BuildStoreUse.Use> uses = use.all();
        return new Shown(setting.revision(), setting.selected().map(place -> shownPlace(place, uses)).orElse(null),
                setting.earlier().stream().map(place -> shownPlace(place, uses)).toList());
    }

    /**
     * Deletes a place that was selected before, with its keys. Never while a build needs it: nobody could read that build
     * any more.
     *
     * @return the setting, or empty when there is no such place
     */
    @Transactional
    Optional<Shown> delete(UUID id) {
        rows.lockRevision(); // A save may bring the place back; one of the two waits for the other.
        if (!rows.lock(id)) {
            return Optional.empty();
        }
        if (id.equals(rows.setting().selectedId())) {
            throw new StoreInUseException("This build store is selected. Select disk or another store first.");
        }
        int waiting = use.all().getOrDefault(id, BuildStoreUse.Use.NONE).waiting();
        if (waiting > 0) {
            throw new StoreInUseException(waiting + " build(s) of work items that have not ended need this build store.");
        }
        rows.delete(id);
        rows.raiseRevision(); // A page that still shows the place would use the keys of another one for it.
        return Optional.of(shown());
    }

    /** Selects disk for finished builds. */
    @Transactional
    Shown useDisk(int seenRevision) {
        lockAt(seenRevision);
        rows.select(null);
        return shown();
    }

    /** Selects this place for finished builds. The answer is read before another save can begin. */
    @Transactional
    Shown useStore(StoreRequest request) {
        lockAt(request.seenRevision());
        Setting before = rows.setting();
        StoreLocation location = request.location();
        Optional<StoreRow> known = before.at(location);
        StoreKeys keys = keysFor(request, before);
        UUID id = known.map(StoreRow::id).orElseGet(UUID::randomUUID);
        StoreRow saved = new StoreRow(id, location, cipher.seal(id, location, keys));
        if (known.isPresent()) {
            rows.update(saved);
        } else {
            rows.insert(saved);
        }
        rows.select(id);
        return shown();
    }

    /**
     * What a test of these values would use: the typed keys, or the saved ones by the same rule as a save. Saved keys need
     * the current revision, because the page names them and another admin may have replaced them.
     */
    StoreConnection connection(StoreRequest request) {
        Setting setting = rows.setting();
        if (request.typedKeys() == null) {
            requireCurrent(setting.revision(), request.seenRevision());
        }
        return new StoreConnection(request.location(), keysFor(request, setting));
    }

    private void lockAt(int seenRevision) {
        requireCurrent(rows.lockRevision(), seenRevision);
    }

    private static void requireCurrent(int revision, int seenRevision) {
        if (revision != seenRevision) {
            throw new StaleSettingException();
        }
    }

    /** A place that is known uses its own keys and no others. Another path takes those of the selected place. */
    private StoreKeys keysFor(StoreRequest request, Setting setting) {
        if (request.typedKeys() != null) {
            return request.typedKeys();
        }
        StoreLocation location = request.location();
        StoreRow source = setting.at(location)
                .or(() -> setting.selected().filter(selected -> selected.location().isSameBucket(location)))
                .filter(saved -> saved.location().pathStyle() == location.pathStyle())
                .orElseThrow(() -> new InvalidStoreException(ENTER_KEYS));
        return keysOf(source).orElseThrow(() -> new InvalidStoreException(KEYS_UNREADABLE));
    }

    private ShownPlace shownPlace(StoreRow place, Map<UUID, BuildStoreUse.Use> uses) {
        return new ShownPlace(place.id(), place.location(), keysOf(place).map(StoreKeys::accessKey).orElse(null),
                uses.getOrDefault(place.id(), BuildStoreUse.Use.NONE));
    }

    private Optional<StoreKeys> keysOf(StoreRow store) {
        return cipher.open(store);
    }
}
