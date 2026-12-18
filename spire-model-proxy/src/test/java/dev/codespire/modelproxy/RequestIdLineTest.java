package dev.codespire.modelproxy;

import dev.codespire.modelproxy.ProxyRoute.Injection;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The request id line: the vendor's id for one answer, never the credential and never free text. */
class RequestIdLineTest {

    private static final String ROUTE = "/TEST/model";

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    private List<String> linesAfter(Map<String, List<String>> headers) {
        new RequestIdLine(new PrintStream(bytes, true, StandardCharsets.UTF_8),
                new Credential(Injection.CHATGPT_SEAT, "TEST-secret", "TEST-account")).record(ROUTE, 200, headers);
        return bytes.toString(StandardCharsets.UTF_8).lines().toList();
    }

    @Test
    void theIdIsWrittenWhateverTheCaseOfItsHeader() {
        assertEquals(List.of("spire-request /TEST/model 200 id=TEST-req_1"),
                linesAfter(Map.of("X-Request-Id", List.of("TEST-req_1"))));
    }

    @Test
    void theFirstNamedHeaderWins() {
        assertEquals(List.of("spire-request /TEST/model 200 id=TEST-first"),
                linesAfter(Map.of("request-id", List.of("TEST-last"), "x-request-id", List.of("TEST-first"))));
    }

    @Test
    void eachFallbackHeaderSuppliesTheIdAlone() {
        assertEquals(List.of("spire-request /TEST/model 200 id=TEST-openai"),
                linesAfter(Map.of("openai-request-id", List.of("TEST-openai"))));
        bytes.reset();
        assertEquals(List.of("spire-request /TEST/model 200 id=TEST-plain"),
                linesAfter(Map.of("request-id", List.of("TEST-plain"))));
    }

    @Test
    void anAnswerWithNoIdWritesNothing() {
        assertEquals(List.of(), linesAfter(Map.of("content-type", List.of("text/event-stream"))));
    }

    @Test
    void aValueThatIsNotAnIdWritesNothing() {
        assertEquals(List.of(), linesAfter(Map.of("x-request-id", List.of("TEST two words"))));
        assertEquals(List.of(), linesAfter(Map.of("x-request-id", List.of("x".repeat(129)))));
    }

    @Test
    void anEchoOfTheCredentialOrTheAccountWritesNothing() {
        assertEquals(List.of(), linesAfter(Map.of("x-request-id", List.of("a-TEST-secret"))));
        assertEquals(List.of(), linesAfter(Map.of("x-request-id", List.of("a-TEST-account"))));
    }
}
