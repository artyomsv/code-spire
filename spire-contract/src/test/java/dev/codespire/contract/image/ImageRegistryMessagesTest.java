package dev.codespire.contract.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** An image registry on its way to a run worker. */
class ImageRegistryMessagesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final UUID ID = new UUID(0, 1);

    private static final ImageRegistryConnection OPEN = new ImageRegistryConnection(ID, 3, "registry.invalid", "team",
            "TEST-robot", "TEST-secret");

    private static final SealedImageRegistry SEALED = new SealedImageRegistry(ID, 3, "TEST-ciphertext");

    @Test
    void bothFormsTravel() throws Exception {
        assertEquals(OPEN, JSON.readValue(JSON.writeValueAsString(OPEN), ImageRegistryConnection.class));
        assertEquals(SEALED, JSON.readValue(JSON.writeValueAsString(SEALED), SealedImageRegistry.class));
    }

    @Test
    void noTextFormHoldsALoginOrAnAddress() {
        assertEquals("ImageRegistryConnection[id=" + ID + ", revision=3]", OPEN.toString());
        assertEquals("SealedImageRegistry[id=" + ID + ", revision=3, connection=***]", SEALED.toString());
    }

    @Test
    void theEncryptedFormBelongsToOneRun() {
        assertEquals("run-registry:TEST-run", SealedImageRegistry.aadForRun("TEST-run"));
    }

    @Test
    void aRegistryWithoutAConnectionOrARevisionIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new SealedImageRegistry(ID, 1, " "));
        assertThrows(IllegalArgumentException.class, () -> new SealedImageRegistry(ID, 0, "TEST-ciphertext"));
        assertThrows(IllegalArgumentException.class,
                () -> new ImageRegistryConnection(ID, 0, "registry.invalid", "", "TEST-robot", "TEST-secret"));
    }
}
