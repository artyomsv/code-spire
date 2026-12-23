package dev.codespire.orchestrator.buildstore;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.objectstore.StoreKeys;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.UUID;

/** Encrypts the keys of a build store. The row's id is the associated data, so a ciphertext opens only in its row. */
@ApplicationScoped
class BuildStoreCipher {

    @Inject
    EncryptionService encryption;

    /** Both keys as they are in the table. */
    record SealedKeys(String accessKey, String secretKey) {
    }

    SealedKeys seal(UUID storeId, StoreKeys keys) {
        return new SealedKeys(encryption.encryptString(keys.accessKey(), aad(storeId)),
                encryption.encryptString(keys.secretKey(), aad(storeId)));
    }

    /** The keys, or empty when they cannot be read, for example after the keyset of the installation was replaced. */
    Optional<StoreKeys> open(UUID storeId, SealedKeys sealed) {
        try {
            return Optional.of(new StoreKeys(encryption.decryptString(sealed.accessKey(), aad(storeId)),
                    encryption.decryptString(sealed.secretKey(), aad(storeId))));
        } catch (IllegalStateException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    private static String aad(UUID storeId) {
        return "build-store:" + storeId;
    }
}
