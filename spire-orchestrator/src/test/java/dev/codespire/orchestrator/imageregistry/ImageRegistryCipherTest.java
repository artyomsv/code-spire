package dev.codespire.orchestrator.imageregistry;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.imagestore.RegistryAddress;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistryRows.RegistryRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the secret of a registry is bound to. */
class ImageRegistryCipherTest {

    private static final UUID ID = new UUID(0, 1);

    private static final RegistryAddress ADDRESS = RegistryAddress.of("registry.invalid", "team");

    private static final RegistryLogin LOGIN = new RegistryLogin(ADDRESS, "TEST-robot", "TEST-secret");

    private final ImageRegistryCipher cipher = new ImageRegistryCipher();

    @BeforeEach
    void aKeysetOfItsOwn() {
        cipher.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
    }

    @Test
    void aSecretMovedToAnotherRowOrHostDoesNotOpen() {
        String sealed = cipher.seal(ID, LOGIN);

        assertEquals(Optional.of(LOGIN), cipher.open(row(ID, ADDRESS, "TEST-robot", sealed)));
        assertEquals(Optional.empty(), cipher.open(row(new UUID(0, 2), ADDRESS, "TEST-robot", sealed)));
        assertEquals(Optional.empty(),
                cipher.open(row(ID, RegistryAddress.of("other.invalid", "team"), "TEST-robot", sealed)));
        assertEquals(Optional.empty(),
                cipher.open(row(ID, RegistryAddress.of("registry.invalid", "other"), "TEST-robot", sealed)));
        assertEquals(Optional.empty(), cipher.open(row(ID, ADDRESS, "TEST-other", sealed)));
        assertEquals(Optional.empty(), cipher.open(row(ID, ADDRESS, "TEST-robot", "not a ciphertext")));
    }

    /** The secret itself opens here: a later version can be stricter than the one that saved the row. */
    @Test
    void anAddressThatIsNotAcceptedGivesNoLogin() {
        String sealed = cipher.encryption.encryptString("TEST-secret",
                ImageRegistryCipher.aad(ID, "TEST/not a host", "", "TEST-robot"));

        assertEquals(Optional.empty(),
                cipher.open(new RegistryRow(ID, "TEST/not a host", "", "TEST-robot", sealed, true, 1)));
    }

    @Test
    void theSecretIsBoundToItsRowColumnAndLogin() {
        assertEquals("image-registry:" + ID + ":secret:16:registry.invalid4:team10:TEST-robot",
                ImageRegistryCipher.aad(ID, "registry.invalid", "team", "TEST-robot"));
    }

    /** The first two would be the same text without the lengths. */
    @Test
    void twoLoginsNeverGiveTheSameText() {
        List<String> bound = List.of(
                ImageRegistryCipher.aad(ID, "registry.invalid", "a", "b"),
                ImageRegistryCipher.aad(ID, "registry.invalid", "", "ab"));

        assertEquals(2, bound.stream().distinct().count());
    }

    private static RegistryRow row(UUID id, RegistryAddress address, String username, String sealed) {
        return new RegistryRow(id, address.host(), address.pathPrefix(), username, sealed, true, 1);
    }
}
