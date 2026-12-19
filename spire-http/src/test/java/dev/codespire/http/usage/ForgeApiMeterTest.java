package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiMeterTest {

    private static final String SOURCE = "scm|api.github.com|12345";

    @Test
    void reportsTheTemplateAndTheBucketNotThePath() {
        List<ForgeApiCall> seen = new ArrayList<>();
        new ForgeApiMeter(seen::add, SOURCE).record("GET", "/repos/a/b/pulls/1?x=1", 200,
                TestHeaders.coreBucket(4990), "");

        assertEquals(1, seen.size());
        ForgeApiCall call = seen.getFirst();
        assertEquals(SOURCE, call.source());
        assertEquals("GET", call.method());
        assertEquals("/repos/{}/{}/pulls/{}", call.pathTemplate());
        assertEquals(200, call.status());
        assertFalse(call.limited());
        assertEquals(4990, call.snapshot().remaining());
    }

    @Test
    void reportsARefusalWithItsRetryAfter() {
        List<ForgeApiCall> seen = new ArrayList<>();
        new ForgeApiMeter(seen::add, SOURCE).record("POST", "/graphql", 403, TestHeaders.of("Retry-After", "60"), "");

        assertTrue(seen.getFirst().limited());
        assertEquals(60, seen.getFirst().retryAfterSeconds());
        assertNull(seen.getFirst().snapshot());
    }

    @Test
    void reportsARequestWithNoResponseAsStatusZero() {
        List<ForgeApiCall> seen = new ArrayList<>();
        new ForgeApiMeter(seen::add, SOURCE).recordNoResponse("GET", "/user");

        assertEquals(0, seen.getFirst().status());
        assertEquals("/user", seen.getFirst().pathTemplate());
    }

    @Test
    void anObserverThatThrowsNeverFailsTheRequest() {
        ForgeApiMeter meter = new ForgeApiMeter(call -> {
            throw new IllegalStateException("TEST-counter-fault");
        }, SOURCE);

        assertDoesNotThrow(() -> meter.record("GET", "/user", 200, TestHeaders.of(), ""));
        assertDoesNotThrow(() -> meter.recordNoResponse("GET", "/user"));
    }

    @Test
    void theNoneMeterDoesNothing() {
        assertDoesNotThrow(() -> ForgeApiMeter.NONE.record("GET", "/user", 200, TestHeaders.of(), ""));
    }
}
