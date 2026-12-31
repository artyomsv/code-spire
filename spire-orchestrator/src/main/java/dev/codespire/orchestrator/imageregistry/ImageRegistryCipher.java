package dev.codespire.orchestrator.imageregistry;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.RegistryAddress;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistryRows.RegistryRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Encrypts the secret of an image registry, and is the only way to open it. The associated data names the row, the column,
 * and the address, path and user name that the secret was saved for. Otherwise a person who can write to the table could
 * change the address, and a test would send the login there.
 */
@ApplicationScoped
class ImageRegistryCipher {

    @Inject
    EncryptionService encryption;

    String seal(UUID id, RegistryLogin login) {
        return encryption.encryptString(login.secret(),
                aad(id, login.address().host(), login.address().pathPrefix(), login.username()));
    }

    /**
     * The login, or empty when it cannot be used: the keyset of the installation was replaced, somebody changed the row
     * without a save, or the saved address is not one that this version accepts.
     */
    Optional<RegistryLogin> open(RegistryRow row) {
        try {
            String secret = encryption.decryptString(row.sealedSecret(),
                    aad(row.id(), row.host(), row.pathPrefix(), row.username()));
            return Optional.of(new RegistryLogin(RegistryAddress.of(row.host(), row.pathPrefix()), row.username(), secret));
        } catch (IllegalStateException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    /** Each part has its length in front, so two different logins never give the same text. */
    static String aad(UUID id, String host, String pathPrefix, String username) {
        String parts = Stream.of(host, pathPrefix, username)
                .map(part -> part.length() + ":" + part).collect(Collectors.joining());
        return "image-registry:" + id + ":secret:" + parts;
    }
}
