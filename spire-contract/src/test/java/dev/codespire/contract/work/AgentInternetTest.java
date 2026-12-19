package dev.codespire.contract.work;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.IntStream;

import static dev.codespire.contract.work.AgentInternet.Mode.HOSTS;
import static dev.codespire.contract.work.AgentInternet.Mode.OFF;
import static dev.codespire.contract.work.AgentInternet.Mode.OPEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentInternetTest {

    @ParameterizedTest
    @ValueSource(strings = {"registry.example.test", "*.example.test", "a-b.c1.example.test", " Registry.Example.TEST "})
    void aHostNameOrEverythingBelowOneIsListed(String host) {
        assertTrue(AgentInternet.validHost(host));
    }

    /** The last three are ways to write an address, which would name a private one without looking like it. */
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "localhost", "*", "*.test", "*example.test", "a.*.example.test", "example.test.", ".example.test",
            "https://example.test", "example.test:8443", "example.test/path", "a b.example.test", "example_x.test",
            "example.test\n.*", "-a.example.test", "10.0.0.1", "2130706433", "0x7f.1"})
    void everythingElseIsNot(String host) {
        assertFalse(AgentInternet.validHost(host));
        assertThrows(IllegalArgumentException.class, () -> new AgentInternet(HOSTS, List.of(host)));
    }

    @Test
    void theSameHostWrittenTwiceIsOneHostAndTheOrderIsFixed() {
        assertEquals(List.of("a.example.test", "b.example.test"),
                new AgentInternet(HOSTS, List.of("B.example.test", " a.example.test ", "b.example.test")).hosts());
    }

    @Test
    void onlyAListNamesHostsAndAListNamesAtLeastOne() {
        assertThrows(IllegalArgumentException.class, () -> new AgentInternet(HOSTS, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AgentInternet(OFF, List.of("a.example.test")));
        assertThrows(IllegalArgumentException.class, () -> new AgentInternet(OPEN, List.of("a.example.test")));
        assertEquals(List.of(), new AgentInternet(OPEN, null).hosts());
    }

    @Test
    void aListIsBounded() {
        List<String> most = IntStream.range(0, AgentInternet.MAX_HOSTS).mapToObj(i -> "h" + i + ".example.test").toList();
        assertEquals(AgentInternet.MAX_HOSTS, new AgentInternet(HOSTS, most).hosts().size());
        List<String> more = IntStream.rangeClosed(0, AgentInternet.MAX_HOSTS).mapToObj(i -> "h" + i + ".example.test").toList();
        assertThrows(IllegalArgumentException.class, () -> new AgentInternet(HOSTS, more));
    }
}
