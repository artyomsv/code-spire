package dev.codespire.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StoreLinkTest {

    private static final String SIGNED = "/TEST-builds/TEST-object?X-Amz-Signature=TEST-signature";

    private static ContainerSpec container(String link, String address) {
        Map<String, String> environment = new HashMap<>();
        if (link != null) {
            environment.put("SPIRE_STORE_GET_URL", link);
        }
        if (address != null) {
            environment.put("SPIRE_STORE_ADDRESS", address);
        }
        return new ContainerSpec("TEST-image:TEST", List.of(), environment, List.of());
    }

    private static StoreLink link(String link, String address) {
        return StoreLink.of(container(link, address)).orElseThrow();
    }

    @Test
    void aContainerWithoutTheVariableHasNoLink() {
        assertFalse(StoreLink.isIn(container(null, "10.0.0.5")));
        assertEquals(Optional.empty(), StoreLink.of(container(null, "10.0.0.5")));
        assertTrue(StoreLink.isIn(container("https://test-store.example" + SIGNED, null)));
    }

    @Test
    void thePortIsTheLinksOwnOrItsSchemesDefault() {
        assertEquals(443, link("https://test-store.example" + SIGNED, null).port());
        assertEquals(80, link("http://test-store.example" + SIGNED, "10.0.0.5").port());
        assertEquals(9000, link("https://test-store.example:9000" + SIGNED, null).port());
        assertEquals(9000, link("http://test-store.example:9000" + SIGNED, "10.0.0.5").port());
    }

    /** TLS proves who answers to a name. Without it, only the address that the run worker checked may be asked. */
    @Test
    void aPlainStoreIsReachedByItsCheckedAddressAndAnyOtherByItsName() {
        StoreLink plain = link("http://test-store.example:9000" + SIGNED, "10.0.0.5");
        StoreLink tls = link("HTTPS://test-store.example" + SIGNED, "10.0.0.5");

        assertTrue(plain.isPlain());
        assertEquals("10.0.0.5", plain.target());
        assertFalse(tls.isPlain());
        assertEquals("test-store.example", tls.target());
        assertNull(link("https://test-store.example" + SIGNED, null).address());
    }

    @Test
    void noTextHoldsTheLink() {
        assertFalse(link("https://test-store.example" + SIGNED, null).toString().contains("TEST"));
        for (String broken : List.of("https://test store.example" + SIGNED, "ftp://test-store.example" + SIGNED,
                "https:" + SIGNED, "TEST-signature")) {
            IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> StoreLink.of(container(broken, null)), broken);
            assertFalse(refused.getMessage().contains("TEST"), refused.getMessage());
            assertNull(refused.getCause());
        }
    }
}
