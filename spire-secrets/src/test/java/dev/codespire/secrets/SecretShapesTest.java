package dev.codespire.secrets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The shapes on their own; the run worker's {@code FailureTextTest} holds them together with a run's own credentials. */
class SecretShapesTest {

    /** Each value is short and has no digit, so only its prefix gives it away and no other shape covers for a lost one. */
    @ParameterizedTest
    @ValueSource(strings = {"ghp_TESTvalue", "github_pat_TESTvalue", "glpat-TESTvalue", "sk-TESTvalue", "xoxb-TESTvalue",
        "AKIATESTVALUE", "eyJTESTvalue"})
    void aTokenIsFoundByThePrefixItsVendorGivesIt(String token) {
        assertEquals("sent [redacted] to it", SecretShapes.clean("sent " + token + " to it"));
    }

    @Test
    void aSentenceWithNoSecretStays() {
        String text = "invalid_api_key: The key was refused. See https://TEST.example.invalid/billing.";

        assertEquals(text, SecretShapes.clean(text));
    }
}
