package dev.codespire.objectstore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What a log line with one of these types in it would show. */
class StoreSecretsTest {

    @Test
    void noKeyIsPrinted() {
        StoreKeys keys = new StoreKeys("TEST-hidden-access", "TEST-hidden-secret");
        StoreLocation location = new StoreLocation("https://s3.example.com", "", "test-bucket", "", true);
        assertFalse(keys.toString().contains("TEST-hidden"), keys.toString());
        String connection = new StoreConnection(location, keys).toString();
        assertFalse(connection.contains("TEST-hidden"), connection);
    }

    @Test
    void noSignedAddressIsPrinted() {
        SignedLink link = new SignedLink(URI.create("https://s3.example.com/TEST-hidden?X-Amz-Signature=TEST-hidden"),
                Instant.EPOCH);
        assertFalse(link.toString().contains("TEST-hidden"), link.toString());
    }

    @Test
    void theSpaceAroundAPastedKeyIsRemoved() {
        StoreKeys keys = new StoreKeys(" TEST-access\n", "\tTEST-secret ");
        assertEquals("TEST-access", keys.accessKey());
        assertEquals("TEST-secret", keys.secretKey());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "TEST-hidden\r\nHost: x", "TEST-hidden key", "TEST-hidden-ä"})
    void aKeyThatNoStoreGivesIsRefusedAndNotRepeated(String typed) {
        InvalidStoreException access = assertThrows(InvalidStoreException.class, () -> new StoreKeys(typed, "TEST-ok"));
        InvalidStoreException secret = assertThrows(InvalidStoreException.class, () -> new StoreKeys("TEST-ok", typed));
        assertFalse(access.getMessage().contains("TEST-hidden"));
        assertFalse(secret.getMessage().contains("TEST-hidden"));
    }

    @Test
    void aKeyOfMoreThan512CharactersIsRefused() {
        assertEquals(512, new StoreKeys("a".repeat(512), "TEST-ok").accessKey().length());
        assertThrows(InvalidStoreException.class, () -> new StoreKeys("a".repeat(513), "TEST-ok"));
    }
}
