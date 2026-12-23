package dev.codespire.orchestrator.buildstore;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.objectstore.StoreKeys;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.UUID;

/**
 * Encrypts the keys of a build store. The associated data names the row and the key, so a ciphertext opens only in its row
 * and only as the key that it is. Otherwise a secret key that was moved to the other column would be shown and sent as the
 * access key.
 */
@ApplicationScoped
class BuildStoreCipher {

    private static final String ACCESS_KEY = "access-key";

    private static final String SECRET_KEY = "secret-key";

    @Inject
    EncryptionService encryption;

    /** Both keys as they are in the table. */
    record SealedKeys(String accessKey, String secretKey) {
    }

    SealedKeys seal(UUID storeId, StoreKeys keys) {
        return new SealedKeys(encryption.encryptString(keys.accessKey(), aad(storeId, ACCESS_KEY)),
                encryption.encryptString(keys.secretKey(), aad(storeId, SECRET_KEY)));
    }

    /** The keys, or empty when they cannot be read, for example after the keyset of the installation was replaced. */
    Optional<StoreKeys> open(UUID storeId, SealedKeys sealed) {
        try {
            return Optional.of(new StoreKeys(encryption.decryptString(sealed.accessKey(), aad(storeId, ACCESS_KEY)),
                    encryption.decryptString(sealed.secretKey(), aad(storeId, SECRET_KEY))));
        } catch (IllegalStateException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    private static String aad(UUID storeId, String key) {
        return "build-store:" + storeId + ":" + key;
    }
}
