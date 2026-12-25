package dev.codespire.secrets;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** The shapes on their own; the run worker's {@code FailureTextTest} holds them together with a run's own credentials. */
class SecretShapesTest {

    /** Each value is short and has no digit, so only its prefix gives it away and no other shape covers for a lost one. */
    @ParameterizedTest
    @ValueSource(strings = {"ghp_TESTvalue", "github_pat_TESTvalue", "glpat-TESTvalue", "sk-TESTvalue", "xoxb-TESTvalue",
        "AKIATESTVALUE", "eyJTESTvalue"})
    void aTokenIsFoundByThePrefixItsVendorGivesIt(String token) {
        assertEquals("sent [redacted] to it", SecretShapes.clean("sent " + token + " to it"));
    }

    static Stream<Arguments> valuesWithAStopInside() {
        return Stream.of(
                // An address: a parenthesis or an apostrophe is a character of its query.
                arguments("See https://TEST.example.invalid/a?f=(one)&access=TESTword.",
                        "See https://TEST.example.invalid/a?[redacted]."),
                arguments("(see https://TEST.example.invalid/a#f='one'&access=TESTword), then",
                        "(see https://TEST.example.invalid/a#[redacted]), then"),
                // A labeled credential of letters only.
                arguments("sent Bearer TESTopaquevalue to it", "sent Bearer [redacted] to it"),
                arguments("sent Basic VEVTVDpURVNU to it", "sent Basic [redacted] to it"),
                // A quoted value goes to the quote that opened it.
                arguments("password=\"TEST two, words\" is wrong", "password=\"[redacted]\" is wrong"),
                arguments("password: 'TEST \"two\" words' is wrong", "password: '[redacted]' is wrong"),
                arguments("cookie=\"a=TEST; b=TESTword\" sent", "cookie=\"[redacted]\" sent"),
                arguments("{\"token\":\"1,TESTword\",\"code\":\"refused\"}",
                        "{\"token\":\"[redacted]\",\"code\":\"refused\"}"),
                arguments("{\"secret\":\"TEST\\\"two words\",\"code\":\"refused\"}",
                        "{\"secret\":\"[redacted]\",\"code\":\"refused\"}"),
                // A JSON text inside a JSON text.
                arguments("{\\\"token\\\":\\\"TEST\\\\\\\"two words\\\",\\\"code\\\":\\\"refused\\\"}",
                        "{\\\"token\\\":\\\"[redacted]\\\",\\\"code\\\":\\\"refused\\\"}"),
                arguments("{\\\"password\\\":\\\"TEST two\\\"}", "{\\\"password\\\":\\\"[redacted]\\\"}"),
                // A cut took the closing quote.
                arguments("password: \"TEST two words", "password: \"[redacted]"),
                arguments("Cookie: a=TEST; b=TESTword", "Cookie: [redacted]"));
    }

    @ParameterizedTest
    @MethodSource("valuesWithAStopInside")
    void aValueIsTakenOutWhole(String text, String expected) {
        assertEquals(expected, SecretShapes.clean(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "invalid_api_key: The key was refused. See https://TEST.example.invalid/billing.",
        "Missing bearer or basic authentication in header",
        "Bearer authentication is required",
        "invalid cookie: The session ended"})
    void aSentenceWithNoSecretStays(String text) {
        assertEquals(text, SecretShapes.clean(text));
    }
}
