package dev.codespire.runworker;

import dev.codespire.secrets.SecretScrub;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** A vendor's words lose every secret and every address of a person, and keep what somebody needs to read. */
class FailureTextTest {

    private static final String KEY = "TEST-model-key-9876543210";

    private static final SecretScrub RUNS = SecretScrub.of(List.of(new SecretScrub.Credential(null, KEY)));

    private static String clean(String text) {
        return FailureText.clean(RUNS, text);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Ask TEST-person+1@mail.example.invalid now. | Ask [redacted] now.",
        "See https://TEST.example.invalid/a?sig=TEST1&x=2 | See https://TEST.example.invalid/a?[redacted]",
        "(https://TEST.example.invalid/a#token=TEST1). | (https://TEST.example.invalid/a#[redacted]).",
        "https://TEST-name:TEST1@git.example.invalid/x | https://[redacted]git.example.invalid/x",
        "Authorization: Digest TEST1 and more | Authorization:[redacted]",
        "sent Bearer TEST0123456789 to it | sent Bearer [redacted] to it",
        "password: TESTword is wrong | password: [redacted] is wrong",
        "client_secret=TESTvalue; next | client_secret=[redacted]; next",
        "{\"access_token\":\"TEST01\"} | {\"access_token\":\"[redacted]\"}",
        "key provided: sk-TEST-other-project | key provided: [redacted]",
        "id a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1 end | id [redacted] end"})
    void aSecretOrAnAddressOfAPersonIsTakenOut(String text, String expected) {
        assertEquals(expected, clean(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "invalid_api_key: The key was refused.",
        "TEST_restricted: See https://TEST.example.invalid/settings/billing for more.",
        "exit 1; codex session: 01234567-89ab-cdef-0123-456789abcdef",
        "This model takes 200000 tokens: the request had 200001.",
        "npm install TEST@1.2.3 failed",
        "first line\nsecond line"})
    void whatNamesNothingSecretStays(String text) {
        assertEquals(text, clean(text));
    }

    /** The run's own key goes first, whole, also when a control character breaks it up. */
    @Test
    void theRunsOwnKeyIsFoundInPieces() {
        assertEquals("key [redacted] end", clean("key " + KEY.substring(0, 9) + "\u0007" + KEY.substring(9) + " end"));
    }

    /** One harness line can be 64 KiB of text the agent chose, and the worker is shared: every shape stays linear. */
    @ParameterizedTest
    @ValueSource(strings = {"a", "a1", "https://", "a@", "token:", "a.", "sk-",
        "https://a?b)", "https://a?))", "token=\"", "token=\"\\", "bearer ", "cookie: a="})
    void aLongHostileLineIsCleanedInTime(String piece) {
        String hostile = piece.repeat(64 * 1024 / piece.length());

        String cleaned = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> clean(hostile + " " + KEY));

        assertFalse(cleaned.contains(KEY));
    }
}
