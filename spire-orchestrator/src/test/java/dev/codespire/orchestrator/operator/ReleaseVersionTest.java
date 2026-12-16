package dev.codespire.orchestrator.operator;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseVersionTest {

    @Test
    void parsesDigitsOnly() {
        assertEquals(Optional.of(new ReleaseVersion(0, 2, 18)), ReleaseVersion.parse("0.2.18"));
        assertEquals("0.2.18", ReleaseVersion.parse("0.2.18").orElseThrow().toString());
        assertEquals(Optional.empty(), ReleaseVersion.parse("v0.2.18"));
        assertEquals(Optional.empty(), ReleaseVersion.parse("0.2"));
        assertEquals(Optional.empty(), ReleaseVersion.parse(""));
        assertEquals(Optional.empty(), ReleaseVersion.parse(null));
    }

    @Test
    void refusesRcSuffix() {
        assertEquals(Optional.empty(), ReleaseVersion.parse("0.2.18-rc1"));
    }

    @Test
    void comparesNumerically() {
        assertTrue(ReleaseVersion.parse("0.2.10").orElseThrow().compareTo(ReleaseVersion.parse("0.2.9").orElseThrow()) > 0);
        assertTrue(ReleaseVersion.parse("1.0.0").orElseThrow().compareTo(ReleaseVersion.parse("0.99.99").orElseThrow()) > 0);
        assertEquals(0, ReleaseVersion.parse("0.2.18").orElseThrow().compareTo(new ReleaseVersion(0, 2, 18)));
    }
}
