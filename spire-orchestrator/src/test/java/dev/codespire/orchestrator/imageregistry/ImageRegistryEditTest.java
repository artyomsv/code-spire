package dev.codespire.orchestrator.imageregistry;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistryRows.RegistryRow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** An edit and a delete whose row was changed after it was read, which the lock should prevent, and a row of an earlier version. */
class ImageRegistryEditTest {

    private static final UUID ID = new UUID(0, 1);

    @Test
    void anUpdateThatChangedNoRowIsAStaleEdit() {
        ImageRegistries registries = new ImageRegistries();
        registries.cipher = new ImageRegistryCipher();
        registries.cipher.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        registries.rows = new RowsChangedMeanwhile();
        TypedRegistry typed = TypedRegistry.of("registry.invalid", "", "TEST-robot", "TEST-secret");

        RegistryRefused refused = assertThrows(RegistryRefused.class,
                () -> registries.change(new ImageRegistries.Edit(ID, 1, typed), "TEST-admin"));

        assertEquals("registry_changed", refused.reason());
    }

    @Test
    void aDeleteThatRemovedNoRowIsAStaleOne() {
        ImageRegistries registries = new ImageRegistries();
        registries.rows = new RowsChangedMeanwhile();

        RegistryRefused refused = assertThrows(RegistryRefused.class, () -> registries.delete(ID, 1));

        assertEquals("registry_changed", refused.reason());
    }

    /** The secret is bound to the address as the row has it, so the row must open with that one. */
    @Test
    void aRowThatWasSavedWithThePortOfDockerHubKeepsItsSecret() {
        ImageRegistries registries = withDockerHubAndItsPort();

        RegistryLogin login = registries.loginForTest(ID, TypedRegistry.of("docker.io", "team", "TEST-robot", null));

        assertEquals("TEST-secret", login.secret());
        assertEquals("docker.io", login.address().host());
    }

    @Test
    void aRowThatWasSavedWithThePortOfDockerHubIsTheSameRegistry() {
        ImageRegistries registries = withDockerHubAndItsPort();
        TypedRegistry typed = TypedRegistry.of("docker.io", "team", "TEST-other", "TEST-other-secret");

        RegistryRefused refused = assertThrows(RegistryRefused.class, () -> registries.add(typed, "TEST-admin"));

        assertEquals("registry_exists", refused.reason());
    }

    @Test
    void editingEitherLegacyDuplicateRefusesTheEditWithoutWritingOrDeleting() {
        List<RegistryRow> saved = List.of(
                new RegistryRow(ID, "docker.io", "x", "TEST-first", "TEST-ciphertext", true, 1),
                new RegistryRow(new UUID(0, 2), "docker.io:443", "x", "TEST-second", "TEST-ciphertext", false, 2));
        ImageRegistries registries = new ImageRegistries();
        registries.rows = new RowsChangedMeanwhile() {
            @Override
            List<RegistryRow> all() {
                return saved;
            }

            @Override
            boolean update(RegistryRow row, String actor) {
                throw new AssertionError("Unexpected update");
            }

            @Override
            boolean delete(UUID id, long revision) {
                throw new AssertionError("Unexpected delete");
            }
        };

        for (RegistryRow row : saved) {
            TypedRegistry typed = TypedRegistry.of(row.host(), row.pathPrefix(), row.username(), "TEST-new-secret");
            ImageRegistries.Edit edit = new ImageRegistries.Edit(row.id(), row.revision(), typed);
            RegistryRefused refused = assertThrows(RegistryRefused.class, () -> registries.change(edit, "TEST-admin"));
            assertEquals("registry_exists", refused.reason());
        }
    }

    private static ImageRegistries withDockerHubAndItsPort() {
        ImageRegistries registries = new ImageRegistries();
        registries.cipher = new ImageRegistryCipher();
        registries.cipher.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        String sealed = registries.cipher.encryption.encryptString("TEST-secret",
                ImageRegistryCipher.aad(ID, "docker.io:443", "team", "TEST-robot"));
        registries.rows = new RowsChangedMeanwhile() {
            @Override
            List<RegistryRow> all() {
                return List.of(new RegistryRow(ID, "docker.io:443", "team", "TEST-robot", sealed, true, 1));
            }
        };
        return registries;
    }

    /** Overrides each method that an edit or a delete reaches, because the others open a database. */
    private static class RowsChangedMeanwhile extends ImageRegistryRows {

        @Override
        void lockForChange() {
        }

        @Override
        List<RegistryRow> all() {
            return List.of(new RegistryRow(ID, "registry.invalid", "", "TEST-robot", "TEST-ciphertext", true, 1));
        }

        @Override
        boolean update(RegistryRow row, String actor) {
            return false;
        }

        @Override
        boolean delete(UUID id, long revision) {
            return false;
        }
    }
}
