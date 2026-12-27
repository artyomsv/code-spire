package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeApiMeterTest {

    private static final String SOURCE = "scm|api.example.invalid|TEST-100";
    private static final ForgeApiRequest READ_PULL = new ForgeApiRequest("GET", "/repos/a/b/pulls/1?x=1");
    private static final ForgeApiRequest READ_USER = new ForgeApiRequest("GET", "/user");

    private final List<ForgeApiCall> seen = new ArrayList<>();
    private final ForgeApiMeter meter = new ForgeApiMeter(seen::add, SOURCE);

    @Test
    void reportsTheTemplateAndTheBucketNotThePath() {
        meter.counted(READ_PULL, TestResponse.ok(TestHeaders.coreBucket(4990)));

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
    void handsTheAnswerBack() {
        TestResponse answer = TestResponse.ok(TestHeaders.of());

        assertSame(answer, meter.counted(READ_USER, answer));
    }

    @Test
    void reportsARefusalWithItsRetryAfter() {
        meter.counted(new ForgeApiRequest("POST", "/graphql"),
                new TestResponse(403, TestHeaders.of("Retry-After", "60"), ""));

        assertTrue(seen.getFirst().limited());
        assertEquals(60, seen.getFirst().retryAfterSeconds());
        assertNull(seen.getFirst().snapshot());
    }

    @Test
    void readsTheWordsOfALimitFromARefusedBodyOnly() {
        meter.counted(READ_USER, new TestResponse(403, TestHeaders.of(), "{\"message\":\"API rate limit exceeded\"}"));
        meter.counted(READ_USER, new TestResponse(200, TestHeaders.of(), "a document about a rate limit"));

        assertTrue(seen.getFirst().limited());
        assertFalse(seen.getLast().limited());
    }

    @Test
    void aSentRequestIsReportedOnceWithItsAnswer() throws Exception {
        TestResponse answer = TestResponse.ok(TestHeaders.of());

        assertSame(answer, meter.sending(READ_USER, () -> answer));
        assertEquals(1, seen.size());
        assertEquals(200, seen.getFirst().status());
    }

    @Test
    void aRequestWithNoResponseIsReportedAsStatusZeroAndStillFails() {
        IOException refused = new IOException("TEST-connection-refused");

        assertSame(refused, assertThrows(IOException.class, () -> meter.sending(READ_USER, () -> {
            throw refused;
        })));
        assertEquals(1, seen.size());
        assertEquals(0, seen.getFirst().status());
        assertEquals("/user", seen.getFirst().pathTemplate());
    }

    /** A caller's time limit ends a request by an interrupt: it was sent, so it is counted. */
    @Test
    void anInterruptedRequestIsReportedAsStatusZeroToo() {
        assertThrows(InterruptedException.class, () -> meter.sending(READ_USER, () -> {
            throw new InterruptedException("TEST-time-limit");
        }));
        assertEquals(1, seen.size());
        assertEquals(0, seen.getFirst().status());
    }

    @Test
    void anObserverThatThrowsNeverFailsTheRequest() {
        ForgeApiMeter broken = new ForgeApiMeter(call -> {
            throw new IllegalStateException("TEST-counter-fault");
        }, SOURCE);
        TestResponse answer = TestResponse.ok(TestHeaders.of());

        assertSame(answer, assertDoesNotThrow(() -> broken.sending(READ_USER, () -> answer)));
        assertDoesNotThrow(() -> broken.recordNoResponse(READ_USER));
    }

    @Test
    void theNoneMeterStillMakesTheCall() throws Exception {
        TestResponse answer = TestResponse.ok(TestHeaders.of());

        assertSame(answer, ForgeApiMeter.NONE.sending(READ_USER, () -> answer));
    }

    @Test
    void aMeterWithNoObserverCountsNothingAndStillWorks() throws Exception {
        TestResponse answer = TestResponse.ok(TestHeaders.of());

        assertSame(answer, new ForgeApiMeter(null, SOURCE).sending(READ_USER, () -> answer));
    }
}
