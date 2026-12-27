package dev.codespire.objectstore;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Signing a link sends nothing, so no server is needed here. */
class SignedLinkTest {

    private static final StoreKeys KEYS = new StoreKeys("TEST-ACCESS-KEY", "TEST-hidden-secret-key");

    @Test
    void theAddressOfAVirtualHostHoldsTheBucket() {
        StoreLocation location = new StoreLocation("https://s3.example.com", "", "test-bucket", "a", false);
        try (ObjectStore store = ObjectStore.open(new StoreConnection(location, KEYS))) {
            SignedLink link = store.signedGet("one", Duration.ofMinutes(5));
            assertEquals("test-bucket.s3.example.com", link.uri().getHost());
            assertEquals("/a/one", link.uri().getPath());
            assertTrue(link.uri().getQuery().contains("X-Amz-Expires=300"), "the life of the link");
            assertFalse(link.uri().toString().contains("TEST-hidden"));
        }
    }

    @Test
    void aLinkLivesFromOneSecondToSevenDays() {
        try (ObjectStore store = ObjectStore.open(new StoreConnection(
                new StoreLocation("https://s3.example.com", "", "test-bucket", "", true), KEYS))) {
            for (Duration wrong : List.of(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(7).plusSeconds(1))) {
                assertThrows(IllegalArgumentException.class, () -> store.signedPut("one", wrong));
                assertThrows(IllegalArgumentException.class, () -> store.signedGet("one", wrong));
            }
        }
    }
}
