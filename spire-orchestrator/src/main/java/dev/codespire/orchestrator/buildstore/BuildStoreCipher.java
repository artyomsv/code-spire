package dev.codespire.orchestrator.buildstore;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.orchestrator.buildstore.BuildStoreRows.StoreRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Encrypts the keys of a build store, and is the only way to open them: a place and its keys belong together, and nothing
 * else checks that. The associated data names three things, and a ciphertext opens only with all of them unchanged:
 *
 * <ul>
 *   <li>the row;
 *   <li>which key it is. Otherwise a secret key that was moved to the other column would be shown and sent as the access key;
 *   <li>the place: the address, the bucket, the path style and the path. Otherwise a person who can write to the table could
 *       change where the keys are used, and a test would send a signed request there.
 * </ul>
 *
 * <p>The region is not in it, because it does not change where a request goes.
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

    SealedKeys seal(UUID storeId, StoreLocation place, StoreKeys keys) {
        return new SealedKeys(encryption.encryptString(keys.accessKey(), aad(storeId, place, ACCESS_KEY)),
                encryption.encryptString(keys.secretKey(), aad(storeId, place, SECRET_KEY)));
    }

    /**
     * The keys, or empty when they cannot be read: the keyset of the installation was replaced, or somebody changed the row
     * without a save.
     */
    Optional<StoreKeys> open(StoreRow store) {
        String accessKeyAad = aad(store.id(), store.location(), ACCESS_KEY);
        String secretKeyAad = aad(store.id(), store.location(), SECRET_KEY);
        try {
            return Optional.of(new StoreKeys(encryption.decryptString(store.keys().accessKey(), accessKeyAad),
                    encryption.decryptString(store.keys().secretKey(), secretKeyAad)));
        } catch (IllegalStateException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    /** Each part of the place has its length in front, so two different places never give the same text. */
    static String aad(UUID storeId, StoreLocation place, String key) {
        String parts = Stream.of(place.endpoint(), place.bucket(), place.pathPrefix(), place.pathStyle() ? "path" : "host")
                .map(part -> part.length() + ":" + part).collect(Collectors.joining());
        return "build-store:" + storeId + ":" + key + ":" + parts;
    }
}
