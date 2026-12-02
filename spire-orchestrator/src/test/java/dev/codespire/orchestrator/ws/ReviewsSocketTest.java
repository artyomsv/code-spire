package dev.codespire.orchestrator.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Real HTTP upgrade and real frames: the reviews socket sends a notice naming a changed review, and no rows. A socket
 * is registered a moment after its handshake, so each case first writes until a notice arrives, then asserts.
 */
@QuarkusTest
class ReviewsSocketTest {

    @Inject
    ReviewProjection projection;

    @Inject
    ObjectMapper mapper;

    @TestHTTPResource("/api/ws/reviews")
    URI endpoint;

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerIsToldWhichReviewChangedAndIsSentNoRows() throws Exception {
        try (Feed feed = open()) {
            settle(feed);
            long pr = ReviewFixtures.newPr();
            ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);

            JsonNode changed = untilNamed(feed, ReviewFixtures.reviewIdFor(pr));
            assertTrue(changed.isArray(), "a notice names ids, it carries no row: " + changed);
        }
    }

    @Test
    @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void theFirstFrameOnAFreshSocketIsANoticeNotASnapshot() throws Exception {
        try (Feed feed = open()) {
            String first = feed.frames.poll(500, TimeUnit.MILLISECONDS);
            if (first != null) {
                assertTrue(mapper.readTree(first).has("changed"), "the socket sent a snapshot on open: " + first);
            }
        }
    }

    /** Writes until a notice names the write: from then on this socket is registered and hears every change. */
    private void settle(Feed feed) throws Exception {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);
        Instant deadline = Instant.now().plusSeconds(10);
        while (Instant.now().isBefore(deadline)) {
            String frame = feed.frames.poll(300, TimeUnit.MILLISECONDS);
            if (frame != null && frame.contains(ReviewFixtures.reviewIdFor(pr))) {
                return;
            }
            if (frame == null) {
                projection.updateStatus(ReviewFixtures.reviewIdFor(pr), "completed");
            }
        }
        fail("no notice reached the socket");
    }

    private JsonNode untilNamed(Feed feed, String reviewId) throws Exception {
        Instant deadline = Instant.now().plusSeconds(10);
        while (Instant.now().isBefore(deadline)) {
            String frame = feed.frames.poll(300, TimeUnit.MILLISECONDS);
            if (frame == null) {
                continue;
            }
            JsonNode changed = mapper.readTree(frame).path("changed");
            if (changed.toString().contains(reviewId)) {
                return changed;
            }
        }
        return fail("no notice named " + reviewId);
    }

    private Feed open() throws Exception {
        Feed feed = new Feed();
        URI uri = URI.create(endpoint.toString().replaceFirst("^http", "ws"));
        feed.socket = feed.client.newWebSocketBuilder().buildAsync(uri, feed).get(10, TimeUnit.SECONDS);
        return feed;
    }

    private static final class Feed implements WebSocket.Listener, AutoCloseable {
        final HttpClient client = HttpClient.newHttpClient();
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final StringBuilder fragments = new StringBuilder();
        WebSocket socket;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            fragments.append(data);
            if (last) {
                frames.add(fragments.toString());
                fragments.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void close() {
            socket.abort();
        }
    }
}
