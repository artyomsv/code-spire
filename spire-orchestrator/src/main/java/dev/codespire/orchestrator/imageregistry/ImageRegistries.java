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
     * @param secretSet false when the saved secret cannot be read and must be typed again
     */
    record Shown(UUID id, RegistryAddress address, String username, boolean secretSet, boolean selected, long revision) {
    }

    /** @param seenRevision the revision that was read */
    record Edit(UUID id, long seenRevision, TypedRegistry typed) {
    }

    /** Whether an admin selected a registry. Its login may still be refused, or its secret unreadable. */
    public boolean hasSelected() {
        return rows.hasSelected();
    }

    List<Shown> shown() {
        return rows.all().stream().map(row -> new Shown(row.id(), row.address(), row.username(),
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
        rows.insert(new RegistryRow(id, login.address(), login.username(), cipher.seal(id, login), before.isEmpty(), 1),
                actor);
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
        rows.update(new RegistryRow(saved.id(), login.address(), login.username(), cipher.seal(saved.id(), login),
                saved.selected(), saved.revision()), actor);
        return shown();
    }

    @Transactional
    List<Shown> select(UUID id, String actor) {
        rows.lockForChange();
        known(id, rows.all());
        rows.select(id, actor);
        return shown();
    }

    /** Deletes the login. Images stay in the registry. When it was the selected one, none is selected afterwards. */
    @Transactional
    List<Shown> delete(UUID id) {
        rows.lockForChange();
        known(id, rows.all());
        rows.delete(id);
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

    private RegistryLogin login(TypedRegistry typed, RegistryRow saved) {
        if (typed.secretOrNull() != null) {
            return new RegistryLogin(typed.address(), typed.username(), typed.secretOrNull());
        }
        if (!saved.address().equals(typed.address()) || !saved.username().equals(typed.username())) {
            throw new RegistryRefused(RegistryRefused.SECRET_REQUIRED);
        }
        return cipher.open(saved).orElseThrow(() -> new RegistryRefused(RegistryRefused.SECRET_REQUIRED));
    }

    private static RegistryRow known(UUID id, List<RegistryRow> rows) {
        return rows.stream().filter(row -> row.id().equals(id)).findFirst()
                .orElseThrow(() -> new RegistryRefused(RegistryRefused.UNKNOWN));
    }

    private static void requireFree(RegistryAddress address, UUID id, List<RegistryRow> rows) {
        if (rows.stream().anyMatch(row -> row.address().equals(address) && !row.id().equals(id))) {
            throw new RegistryRefused(RegistryRefused.EXISTS);
        }
    }
}
