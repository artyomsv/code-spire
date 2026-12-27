package dev.codespire.orchestrator.factory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The operator's list of agent images with a toolchain: one string, read whole or refused at startup. */
class ToolchainImagesTest {

    private static final String DIGEST = "TEST-registry:5000/agent@sha256:" + "0".repeat(64);

    @Test
    void eachEntryNamesAHarnessANameAndAnImage() {
        Map<HarnessImage, String> read = ToolchainImages.parse(
                "codex/test-java=TEST-registry/agent-java:1, claude_code/test-go=" + DIGEST + ",");

        assertEquals(Map.of(new HarnessImage("codex", "test-java"), "TEST-registry/agent-java:1",
                new HarnessImage("claude_code", "test-go"), DIGEST), read);
        assertTrue(ToolchainImages.parse(" ").isEmpty());
    }

    @Test
    void aSetupMayChooseOnlyItsOwnHarnessesNames() {
        ToolchainImages images = new ToolchainImages();
        images.configured = Optional.of("codex/test-b=TEST-b:1,codex/test-a=TEST-a:1,claude_code/test-c=TEST-c:1");

        assertEquals(List.of("test-a", "test-b"), images.namesFor("codex"));
        assertEquals(List.of(), images.namesFor("TEST-other"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"codex=TEST-a:1", "codex/Test=TEST-a:1", "codex/test_x=TEST-a:1", "codex/test-a=", "codex/test-a",
            "codex/test-a=TEST a:1", "codex/test-a=TEST-a:1,codex/test-a=TEST-b:1"})
    void aListThatCannotBeReadIsRefusedByTheVariablesName(String text) {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> ToolchainImages.parse(text));

        assertTrue(refused.getMessage().contains("SPIRE_FACTORY_TOOLCHAIN_IMAGES"), refused.getMessage());
    }

    /** The refusal stops the start and is logged, so it says where the entry is and never what is in it. */
    @Test
    void aRefusedEntryIsNamedByItsPositionOnly() {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> ToolchainImages.parse(
                "codex/test-a=TEST-a:1,codex/test-b=https://TEST-user:TEST-secret@registry.example.invalid/agent?token=TEST-secret"));

        assertTrue(refused.getMessage().contains("entry 2"), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-secret"), refused.getMessage());
    }
}
