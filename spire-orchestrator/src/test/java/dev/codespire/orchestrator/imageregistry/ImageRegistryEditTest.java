package dev.codespire.orchestrator.imageregistry;

import dev.codespire.encryption.EncryptionService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** An edit and a delete whose row was changed after it was read, which the lock should prevent. */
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

    /** Overrides each method that an edit or a delete reaches, because the others open a database. */
    private static final class RowsChangedMeanwhile extends ImageRegistryRows {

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
