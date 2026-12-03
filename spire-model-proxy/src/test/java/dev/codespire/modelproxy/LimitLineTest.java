package dev.codespire.modelproxy;

import dev.codespire.modelproxy.ProxyRoute.Injection;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The limit line: three kinds of header, plain numbers only, never the credential, one line per change. */
class LimitLineTest {

    private static final String ROUTE = "/TEST/model";

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final Clock clock = Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC);

    private LimitLine limitLine() {
        return limitLine("TEST-secret");
    }

    private LimitLine limitLine(String secret) {
        return new LimitLine(new PrintStream(bytes, true, StandardCharsets.UTF_8),
                new Credential(Injection.CHATGPT_SEAT, secret, "TEST-account"), clock);
    }

    private List<String> lines() {
        return bytes.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private static Map<String, List<String>> headers(String... namesAndValues) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put(namesAndValues[i], List.of(namesAndValues[i + 1]));
        }
        return map;
    }

    @Test
    void everyLimitedAnswerIsWritten() {
        LimitLine limitLine = limitLine();
        limitLine.record(ROUTE, 429, headers("Retry-After", "60"));
        limitLine.record(ROUTE, 429, headers("Retry-After", "60"));

        String expected = "spire-limit /TEST/model 429 at=1000 retry-after=60";
        assertEquals(List.of(expected, expected), lines());
    }

    @Test
    void anUnchangedUsageIsWrittenOnce() {
        LimitLine limitLine = limitLine();
        limitLine.record(ROUTE, 200, headers("x-codex-primary-used-percent", "40"));
        limitLine.record(ROUTE, 200, headers("x-codex-primary-used-percent", "40"));
        assertEquals(List.of("spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=40"), lines());

        limitLine.record(ROUTE, 200, headers("x-codex-primary-used-percent", "41"));
        assertEquals(2, lines().size());
        assertEquals("spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=41", lines().get(1));
    }

    @Test
    void aLimitedAnswerMovesTheBaselineSoTheSameUsageAfterItIsWrittenAgain() {
        LimitLine limitLine = limitLine();
        limitLine.record(ROUTE, 200, headers("x-codex-primary-used-percent", "40"));
        limitLine.record(ROUTE, 429, headers("retry-after", "60"));
        limitLine.record(ROUTE, 200, headers("x-codex-primary-used-percent", "40"));

        assertEquals(List.of(
                "spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=40",
                "spire-limit /TEST/model 429 at=1000 retry-after=60",
                "spire-limit /TEST/model 200 at=1000 x-codex-primary-used-percent=40"), lines());
    }

    @Test
    void aSuccessWithNoCodexPairIsNotWritten() {
        limitLine().record(ROUTE, 200, headers("retry-after", "5"));

        assertEquals(List.of(), lines());
    }

    @Test
    void aValueThatIsNotAPlainNumberIsNotWritten() {
        limitLine().record(ROUTE, 429, headers(
                "retry-after", "Wed, 21 Oct 2015 07:28:00 GMT",
                "x-codex-a", "-1",
                "x-codex-b", "1e5",
                "x-codex-c", "1234567890123"));

        assertEquals(List.of("spire-limit /TEST/model 429 at=1000"), lines());
    }

    @Test
    void neitherTheTokenNorTheAccountIdIsWritten() {
        limitLine().record(ROUTE, 429, headers("x-codex-x", "TEST-secret", "x-codex-y", "TEST-account",
                "retry-after", "60"));
        assertEquals(List.of("spire-limit /TEST/model 429 at=1000 retry-after=60"), lines());

        bytes.reset();
        limitLine("60").record(ROUTE, 429, headers("retry-after", "60", "x-codex-z", "7"));
        assertEquals(List.of("spire-limit /TEST/model 429 at=1000 x-codex-z=7"), lines());
        assertFalse(bytes.toString(StandardCharsets.UTF_8).contains("TEST-secret"));
    }

    @Test
    void namesAreSortedLowerCasedAndBoundedToSixteen() {
        List<String> pairs = new ArrayList<>();
        for (int i = 19; i >= 0; i--) {
            pairs.add("X-Codex-N" + String.format("%02d", i));
            pairs.add(String.valueOf(i));
        }
        limitLine().record(ROUTE, 429, headers(pairs.toArray(new String[0])));

        StringBuilder expected = new StringBuilder("spire-limit /TEST/model 429 at=1000");
        for (int i = 0; i < 16; i++) {
            expected.append(" x-codex-n").append(String.format("%02d", i)).append('=').append(i);
        }
        assertEquals(List.of(expected.toString()), lines());
    }

    @Test
    void aHeaderOutsideTheThreeKindsIsIgnored() {
        limitLine().record(ROUTE, 429, headers("x-ratelimit-remaining-requests", "5"));

        assertEquals(List.of("spire-limit /TEST/model 429 at=1000"), lines());
    }
}
