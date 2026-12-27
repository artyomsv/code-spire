package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.StoreLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the keys of a store are bound to. */
class BuildStoreCipherTest {

    private static final UUID STORE = new UUID(0, 1);

    /** The first two would be the same text without the lengths. */
    @Test
    void twoPlacesNeverGiveTheSameText() {
        List<StoreLocation> places = List.of(
                new StoreLocation("https://store.invalid", "", "test-bucket", "a", true),
                new StoreLocation("https://store.invalid", "", "test-bucketa", "", true),
                new StoreLocation("https://store.invalid", "", "test-bucket", "", true),
                new StoreLocation("https://store.invalid", "", "test-bucket", "a", false),
                new StoreLocation("https://store.invalid/a", "", "test-bucket", "a", true),
                new StoreLocation("http://store.invalid", "", "test-bucket", "a", true));
        assertEquals(places.size(), places.stream().map(BuildStoreCipherTest::boundTo).distinct().count());
    }

    @Test
    void anotherSpellingOfTheAddressAndAnotherRegionAreTheSamePlace() {
        assertEquals(boundTo(new StoreLocation("https://store.invalid", "", "test-bucket", "a", true)),
                boundTo(new StoreLocation("HTTPS://Store.INVALID:443/", "eu-north-1", "test-bucket", "a/", true)));
    }

    private static String boundTo(StoreLocation place) {
        return BuildStoreCipher.aad(STORE, place, "access-key");
    }
}
