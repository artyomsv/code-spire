package dev.codespire.orchestrator.work;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LabelNamesTest {

    @Test
    void namesKeepEveryCharacter() {
        Set<String> names = Set.of("TEST: a, b", "TEST\nline", "TEST \"quoted\"", "TEST \u00fc");

        assertEquals(names, LabelNames.decode(LabelNames.encode(names)));
        assertEquals(Set.of(), LabelNames.decode(LabelNames.encode(Set.of())), "no label is not the same as unknown labels");
    }

    @Test
    void aNullEntryIsNoName() {
        assertEquals(Set.of("TEST-a"), LabelNames.decode("[null,\"TEST-a\"]".getBytes(StandardCharsets.UTF_8)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "TEST-secret", "{\"TEST-secret\":1}", "[\"TEST-secret\""})
    void whatIsNoListIsRefusedWithoutQuotingIt(String stored) {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> LabelNames.decode(stored.getBytes(StandardCharsets.UTF_8)));

        assertFalse(refused.getMessage().contains("TEST-secret"));
        assertNull(refused.getCause());
    }
}
