package dev.codespire.contract.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class HostPlaceTest {

    @Test
    void aHostIsNamedByItsArmAndItsOwnName() {
        assertEquals("test:TEST-Host", HostPlace.host("TEST", "TEST-Host"));
    }

    /** A daemon names itself with twelve groups and colons between them, or with a UUID. */
    @Test
    void theNamesOfRealHostsAreValid() {
        for (String id : List.of("ABCD:EFGH:IJKL", "00000000-0000-0000-0000-000000000680", "spire-runs", "h", "a".repeat(128))) {
            assertTrue(HostPlace.isValid(HostPlace.host("TEST", id)), id);
        }
    }

    @Test
    void aBuildOnADiskIsReadByItsHostOnly() {
        assertTrue(HostPlace.admits("test:TEST-a", "test:TEST-a"));
        assertFalse(HostPlace.admits("test:TEST-a", "test:TEST-b"));
        assertFalse(HostPlace.admits("test:TEST-a", "other:TEST-a"));
    }

    @Test
    void aBuildOfTheWholeArmIsReadByEachOfItsHosts() {
        String place = HostPlace.anyOf("TEST");

        assertTrue(HostPlace.isValid(place));
        assertTrue(HostPlace.admits(place, "test:TEST-a") && HostPlace.admits(place, "test:TEST-b"));
        assertFalse(HostPlace.admits(place, "tester:TEST-a"));
        assertFalse(HostPlace.admits(place, "other:TEST-a"));
    }

    @Test
    void whatNobodySaidRefusesNothing() {
        assertTrue(HostPlace.admits(null, "test:TEST-a"));
        assertTrue(HostPlace.admits("test:TEST-a", null));
    }

    @Test
    void aNameThatIsAPrefixIsAnotherHost() {
        assertFalse(HostPlace.admits("test:TEST-a", "test:TEST-ab"));
        assertFalse(HostPlace.admits("test:TEST-a", "test:TEST-a:b"));
    }

    @Test
    void anArmAloneNamesNoHost() {
        assertTrue(HostPlace.isHost("test:TEST-a"));
        assertFalse(HostPlace.isHost("test"));
        assertFalse(HostPlace.isHost(null));
    }

    @Test
    void aNameWithOtherSignsIsNotValid() {
        for (String id : List.of("", " ", "a b", "-a", "a'b", "a\nb", "a/b", "a".repeat(129))) {
            assertFalse(HostPlace.isValid(HostPlace.host("TEST", id)), id);
        }
        assertFalse(HostPlace.isValid(null));
    }
}
