package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.RegistryAddress;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistryRows.RegistryRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * The image registries that admins saved, and which one of them gets the images that the app makes.
 *
 * <p>A saved secret is used only for the address, the path and the user name it was saved for. Otherwise an admin who
 * cannot read the secret could have it sent to a server of their own.
 */
@ApplicationScoped
public class ImageRegistries {

    @Inject
    ImageRegistryRows rows;

    @Inject
    ImageRegistryCipher cipher;

    /**
     * A registry as an admin sees it. It has no field for the secret.
     *
     * @param secretSet false when the saved secret cannot be read, or its address is not accepted any more: both are typed
     *                  again
     */
    record Shown(UUID id, String host, String pathPrefix, String username, boolean secretSet, boolean selected,
                 long revision) {

        @Override
        public String toString() {
            return "Shown[id=" + id + "]";
        }
    }

    /** @param seenRevision the revision that was read */
    record Edit(UUID id, long seenRevision, TypedRegistry typed) {
    }

    /**
     * Whether an admin selected a registry. It is true also when the saved secret cannot be read, and then
     * {@link SealedImageRegistries#selected} is empty.
     */
    public boolean hasSelected() {
        return rows.hasSelected();
    }

    /** Whether a run worker gets a registry to save images in: one is selected, and its saved login can be used. */
    public boolean hasUsable() {
        return rows.all().stream().anyMatch(row -> row.selected() && cipher.open(row).isPresent());
    }

    List<Shown> shown() {
        return rows.all().stream().map(row -> new Shown(row.id(), row.host(), row.pathPrefix(), row.username(),
                cipher.open(row).isPresent(), row.selected(), row.revision())).toList();
    }

    /** The first registry is selected. After that only {@link #select} changes which one is. */
    @Transactional
    List<Shown> add(TypedRegistry typed, String actor) {
        rows.lockForChange();
        List<RegistryRow> before = rows.all();
        if (typed.secretOrNull() == null) {
            throw new RegistryRefused(RegistryRefused.SECRET_REQUIRED);
        }
        UUID id = UUID.randomUUID();
        requireFree(typed.address(), id, before);
        RegistryLogin login = new RegistryLogin(typed.address(), typed.username(), typed.secretOrNull());
        rows.insert(row(id, login, before.isEmpty(), 1), actor);
        return shown();
    }

    @Transactional
    List<Shown> change(Edit edit, String actor) {
        rows.lockForChange();
        List<RegistryRow> before = rows.all();
        RegistryRow saved = known(edit.id(), before);
        if (saved.revision() != edit.seenRevision()) {
            throw new RegistryRefused(RegistryRefused.CHANGED);
        }
        RegistryLogin login = login(edit.typed(), saved);
        requireFree(login.address(), saved.id(), before);
        if (!rows.update(row(saved.id(), login, saved.selected(), edit.seenRevision()), actor)) {
            throw new RegistryRefused(RegistryRefused.CHANGED);
        }
        return shown();
    }

    @Transactional
    List<Shown> select(UUID id, String actor) {
        rows.lockForChange();
        known(id, rows.all());
        rows.select(id, actor);
        return shown();
    }

    /**
     * Deletes the login. Images stay in the registry. When it was the selected one, none is selected afterwards.
     *
     * @param seenRevision the revision that was read
     */
    @Transactional
    List<Shown> delete(UUID id, long seenRevision) {
        rows.lockForChange();
        if (known(id, rows.all()).revision() != seenRevision || !rows.delete(id, seenRevision)) {
            throw new RegistryRefused(RegistryRefused.CHANGED);
        }
        return shown();
    }

    /**
     * What a test of these values would use, by the same rule as a save. It holds no connection when it returns.
     *
     * @param idOrNull the row whose saved secret may be used
     */
    RegistryLogin loginForTest(UUID idOrNull, TypedRegistry typed) {
        if (typed.secretOrNull() == null && idOrNull == null) {
            throw new RegistryRefused(RegistryRefused.SECRET_REQUIRED);
        }
        return typed.secretOrNull() == null ? login(typed, known(idOrNull, rows.all()))
                : new RegistryLogin(typed.address(), typed.username(), typed.secretOrNull());
    }

    private RegistryRow row(UUID id, RegistryLogin login, boolean isSelected, long revision) {
        return new RegistryRow(id, login.address().host(), login.address().pathPrefix(), login.username(),
                cipher.seal(id, login), isSelected, revision);
    }

    private RegistryLogin login(TypedRegistry typed, RegistryRow saved) {
        if (typed.secretOrNull() != null) {
            return new RegistryLogin(typed.address(), typed.username(), typed.secretOrNull());
        }
        if (!saved.isAt(typed.address()) || !saved.username().equals(typed.username())) {
            throw new RegistryRefused(RegistryRefused.SECRET_REQUIRED);
        }
        return cipher.open(saved).orElseThrow(() -> new RegistryRefused(RegistryRefused.SECRET_REQUIRED));
    }

    private static RegistryRow known(UUID id, List<RegistryRow> rows) {
        return rows.stream().filter(row -> row.id().equals(id)).findFirst()
                .orElseThrow(() -> new RegistryRefused(RegistryRefused.UNKNOWN));
    }

    private static void requireFree(RegistryAddress address, UUID id, List<RegistryRow> rows) {
        if (rows.stream().anyMatch(row -> row.isAt(address) && !row.id().equals(id))) {
            throw new RegistryRefused(RegistryRefused.EXISTS);
        }
    }
}
