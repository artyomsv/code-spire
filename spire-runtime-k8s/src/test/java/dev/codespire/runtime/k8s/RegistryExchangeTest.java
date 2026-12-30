package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.RecordedRegistry.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.ImageReadFailure.Category;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RegistryExchangeTest extends RegistryExchangeFixture {
    @Test
    void eachStageRetriesOnlyItsOwnGetAndKeepsTheFirstPin() {
        reply(503, "");
        reply(401, "", Map.of("WWW-Authenticate", List.of(resource("challenge.txt").trim())));
        script.add((request, handler) -> CompletableFuture.failedFuture(new ConnectException()));
        reply(200, resource("token.json"));
        script.add((request, handler) -> CompletableFuture.failedFuture(new HttpTimeoutException("timeout")));
        reply(200, INDEX);
        reply(502, "");
        reply(200, MANIFEST);
        reply(500, "");
        reply(302, "", Map.of("Location", List.of("https://cdn.example/blob?signature=TEST")));
        script.add((request, handler) -> {
            handler.apply(answer(request, 200, "", Map.of()));
            return CompletableFuture.failedFuture(new IOException("truncated body"));
        });
        reply(200, CONFIG);

        ImageDescription result = describe();
        assertEquals("ghcr.io/" + RecordedRegistry.REPOSITORY + "@" + RecordedRegistry.sha256(INDEX), result.pinned());
        assertEquals("spire-publisher", result.labels().get("org.opencontainers.image.title"));
        assertEquals(List.of(250L, 250L, 250L, 250L, 250L, 250L), sleeps);
        assertEquals(12, sent.size());
        for (int i = 0; i < sent.size(); i += 2) {
            assertEquals(sent.get(i).uri(), sent.get(i + 1).uri());
            assertEquals(sent.get(i).headers(), sent.get(i + 1).headers());
        }
        assertEquals(List.of("", "Basic dXNlcjpwYXNz", "Bearer TEST-token", "Bearer TEST-token",
                "Bearer TEST-token", ""), List.of(0, 2, 4, 6, 8, 10).stream()
                .map(i -> sent.get(i).headers().firstValue("Authorization").orElse("")).toList());
        assertTrue(sent.get(6).uri().getPath().endsWith(RecordedRegistry.sha256(MANIFEST)));
        assertTrue(sent.get(8).uri().getPath().endsWith(RecordedRegistry.sha256(CONFIG)));
        assertEquals("cdn.example", sent.getLast().uri().getHost());
    }

    @Test
    void threeSendsAtMostWithFallbackForMissingAndMalformedHints() {
        reply(503, "");
        limited("later");
        reply(599, "");
        fault(Category.HTTP, 599, 3, 250L, 750L);
    }

    @Test
    void secondsAndDateUseTheWholeBudgetAcrossStages() {
        limited("1");
        reply(200, MANIFEST);
        limited("Wed, 30 Dec 2026 12:00:02 GMT");
        reply(200, CONFIG);
        assertEquals("spire-publisher", describe().labels().get("org.opencontainers.image.title"));
        assertEquals(4, sent.size());
        assertEquals(List.of(1000L, 1000L), sleeps);
    }

    @Test
    void pastDatesAreDueNowAndTheNextRequestCannotBorrowMoreSleep() {
        limited("Wed, 30 Dec 2026 11:59:59 GMT");
        limited("2");
        reply(200, MANIFEST);
        reply(503, "");
        fault(Category.HTTP, 503, 4, 2000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3", "9999999999999999999999999", "Wed, 30 Dec 2026 12:00:03 GMT"})
    void neverShortensAnExcessiveHint(String hint) {
        limited(hint);
        fault(Category.HTTP, 429, 1);
    }

    @Test
    void aWaitReachingTheDeadlineIsRefusedEvenWithSleepBudgetLeft() {
        almostExpired();
        limited("1");
        fault(Category.HTTP, 429, 4, 250L);
        assertEquals(Duration.ofSeconds(1), sent.getLast().timeout().orElseThrow());
    }

    @Test
    void oversleepCannotStartAnotherRequest() {
        reply(503, "");
        oversleep = 90_000;
        fault(Category.TIMEOUT, null, 1, 250L);
    }

    @Test
    void aLateFinalBodyCannotCompleteTheLookup() {
        almostExpired();
        slow(200, CONFIG, 1000);
        fault(Category.TIMEOUT, 200, 4, 250L);
    }

    @Test
    void anInterruptedRefusalBodyCannotTurnIntoAnotherRequest() {
        script.add((request, handler) -> {
            handler.apply(answer(request, 403, "", Map.of()));
            return CompletableFuture.failedFuture(new IOException());
        });
        fault(Category.TRANSPORT, 403, 1);
    }

    @Test
    void aRetryDoesNotResetTheThreeHopLimit() {
        for (int i = 0; i < 4; i++) {
            if (i == 2) reply(503, "");
            reply(302, "", Map.of("Location", List.of("https://cdn.example/" + i)));
        }
        fault(Category.REDIRECT, 302, 5, 250L);
        assertEquals("/2", sent.getLast().uri().getPath());
    }

    @Test
    void bodySharesTheRequestTimeoutAndTheLastSecondOfTheLookup() {
        CompletableFuture<?> first = stalledBody(29_900, false);
        slow(200, INDEX, 29_750);
        slow(200, MANIFEST, 29_000);
        CompletableFuture<?> last = stalledBody(900, false);
        fault(Category.TIMEOUT, 200, 4, 250L);
        assertTrue(first.isCancelled());
        assertTrue(last.isCancelled());
        assertEquals(90_000, millis);
    }

    @Test
    void interruptedBodyCancelsTheFutureAndRestoresInterruption() {
        CompletableFuture<?> pending = stalledBody(29_900, true);
        try {
            fault(Category.INTERRUPTED, null, 1);
            assertTrue(pending.isCancelled());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptedWaitEndsTheLookup() {
        reply(503, "");
        interruptSleep = true;
        try {
            fault(Category.INTERRUPTED, null, 1, 250L);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void cancelledFutureEndsTheLookup() {
        script.add((request, handler) -> {
            CompletableFuture<HttpResponse<byte[]>> cancelled = new CompletableFuture<>();
            cancelled.cancel(true);
            return cancelled;
        });
        fault(Category.INTERRUPTED, null, 1);
    }

    @Test
    void permanentFaultsEndTheLookupImmediately() {
        reply(404, "");
        fault(Category.NOT_FOUND, 404, 1);
        reply(403, "");
        fault(Category.ACCESS, 403, 2);
        reply(200, "bad");
        fault(Category.INVALID_DATA, 200, 3);
        reply(200, INDEX, Map.of("Docker-Content-Digest", List.of("wrong")));
        fault(Category.DIGEST, 200, 4);
        reply(302, "", Map.of("Location", List.of("http://cdn.example/blob")));
        fault(Category.REDIRECT, 302, 5);
        script.add((request, handler) -> {
            handler.apply(answer(request, 200, "", Map.of()));
            return CompletableFuture.failedFuture(new BoundedBody.TooLarge());
        });
        fault(Category.SIZE, 200, 6);
    }
}
