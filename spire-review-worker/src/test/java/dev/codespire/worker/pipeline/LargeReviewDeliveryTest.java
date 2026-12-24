package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.PostProgress;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.worker.pipeline.RecordingReviewServer.Write;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static dev.codespire.contract.review.ReviewVerdict.REQUEST_CHANGES;
import static dev.codespire.contract.review.Severity.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@QuarkusTest
class LargeReviewDeliveryTest {
    private static final RepoRef REPO = new RepoRef("acme", "web");
    private static final String HEAD = "cafe123";
    private static final String FILE = "src/New.java";
    private static final String SUMMARY = "TEST-round-summary";
    private static final Pattern TAG = Pattern.compile("item[0-9]+!");
    private static final String DIFF = """
            diff --git a/src/New.java b/src/New.java
            new file mode 100644
            --- /dev/null
            +++ b/src/New.java
            @@ -0,0 +1,100 @@
            """ + "+added\n".repeat(100);

    @Inject CommentIdempotencyStore store;
    @Inject DataSource database;
    @Inject ObjectMapper wire;
    @Inject dev.codespire.encryption.EncryptionService encryptionService;
    private RecordingReviewServer github;
    private PostComments post;
    private List<Integer> expected;
    private enum Crash { BEFORE_RECEIPT, BEFORE_EMIT, NONE }
    private static final class PowerLoss extends Error {}

    @BeforeEach
    void start() throws IOException {
        github = new RecordingReviewServer();
        List<Severity> mix = List.of(NIT, MINOR, BLOCKER, INFO, MAJOR);
        // Descending lines distinguish stable ties from sorting by location.
        List<Finding> findings = IntStream.range(0, 100).mapToObj(i ->
                finding(100 - i, mix.get(i % 5), 100 - i)).toList();
        post = command(findings);
        expected = List.of(BLOCKER, MAJOR, MINOR, INFO, NIT).stream()
                .flatMap(level -> findings.stream().filter(f -> f.severity() == level))
                .map(f -> f.range().startLine()).toList();
    }

    @AfterEach void stop() throws java.sql.SQLException {
        if (github != null) github.close();
        if (post == null) return;
        try (java.sql.Connection c = database.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM review_part WHERE review_id = ? AND head = ? AND run_token = ?")) {
            ps.setString(1, post.reviewId());
            ps.setString(2, HEAD);
            ps.setString(3, post.runToken());
            ps.executeUpdate();
        }
    }

    @Test
    void cleanDelivery() {
        pace(0, 1);
        verifyCompletion(1, List.of(50, 50));
        assertTrue(github.refused.isEmpty());
    }

    @Test
    void lostAcceptanceIsReconciledBeforeResizingTheContinuation() {
        interrupt(Crash.BEFORE_RECEIPT);
        assertNull(checkpoint().accepted);
        pace(0, 1);
        resizeContinuation();
    }

    @Test
    void lostProgressEventReplaysTheSavedPauseBeforeResizing() {
        interrupt(Crash.BEFORE_EMIT);
        assertEquals(2, checkpoint().current);
        int requests = github.requests;
        pace(0, 1);
        assertEquals(requests, github.requests);
        resizeContinuation();
    }

    private ReviewPart.Receipt checkpoint() {
        return new ReviewPart(new ObjectMapper(), store.parts(), ReviewPart.primary(post)).receipt;
    }

    private void interrupt(Crash point) {
        assertThrows(PowerLoss.class, () -> dispatch(0, point));
        assertEquals(1, github.accepted.size());
        assertTrue(github.refused.isEmpty());
    }

    private void resizeContinuation() {
        ReviewPart.Receipt primary = checkpoint();
        assertEquals("701", primary.accepted.reviewRef());
        github.refuseNext = true;
        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, dispatch(1));
        assertTrue(failure.retryable() && failure.contentCreationLimited());
        assertEquals(120, failure.retryAfterSeconds());
        assertEquals(1, failure.dispatchRevision());
        assertEquals(1, github.refused.size());
        Write refused = github.refused.getFirst();
        assertEquals(github.accepted.getFirst().at().plusSeconds(60), refused.at());
        verifyPage(refused, 2);
        List<Integer> displaced = new ArrayList<>();
        refused.comments().forEach(c -> displaced.add(c.required("line").asInt()));
        assertEquals(expected.subList(50, 100), displaced);
        github.now = refused.at().plusSeconds(119);
        assertEquals(failure, dispatch(1));
        github.now = refused.at().plusSeconds(120);
        pace(2, 2);
        assertEquals(github.accepted.get(1).at(), refused.at().plusSeconds(120));
        verifyCompletion(3, List.of(50, 25, 25));
        assertEquals(primary.accepted, checkpoint().accepted);
        assertEquals(primary.pages.getFirst(), checkpoint().pages.getFirst());
        assertEquals(1, github.refused.size());
    }

    private void pace(int revision, int part) {
        Instant due = github.now.plusSeconds(60);
        PostProgress wait = new PostProgress(post.reviewId(), HEAD, post.runToken(), part, revision, due);
        assertEquals(wait, dispatch(revision));
        assertEquals(part, github.accepted.size());
        int requests = github.requests;
        github.now = due.minusMillis(1);
        assertEquals(new PostProgress(post.reviewId(), HEAD, post.runToken(), part, revision + 1, due),
                dispatch(revision + 1));
        assertEquals(requests, github.requests);
        github.now = due;
    }

    @Test
    void sharedAnchorRanksByItsLaterBlockerAndWholeMultibyteEntriesSurviveOverflow() {
        List<Finding> findings = new ArrayList<>(List.of(
                finding(8, MAJOR, 8), finding(4, NIT, 4), finding(4, BLOCKER, 5)));
        String padding = "界".repeat(10_000);
        for (int i = 101; i <= 105; i++) {
            findings.add(new Finding(null, null, INFO, tag(i) + padding, null));
        }
        post = command(findings);
        expected = List.of(4, 8);
        pace(0, 1);
        pace(1, 2);
        verifyCompletion(2, List.of(2, 0, 0));
        JsonNode shared = github.accepted.getFirst().comments().get(0);
        assertEquals(List.of(tag(4), tag(5)), tags(shared.path("body").asText()));
        List<String> entries = github.accepted.stream().flatMap(w -> w.body().lines()).filter(s -> s.startsWith("- "))
                .map(s -> s.substring(s.indexOf("item"))).toList();
        assertEquals(IntStream.rangeClosed(101, 105).mapToObj(i -> tag(i) + padding).toList(), entries);
    }

    private void verifyCompletion(int revision, List<Integer> sizes) {
        CommentsPosted result = assertInstanceOf(CommentsPosted.class, dispatch(revision));
        int requests = github.requests;
        assertEquals(result, dispatch(0));
        assertEquals(result, dispatch(revision));
        assertEquals(requests, github.requests);
        assertEquals(List.of(), github.unexpected);
        assertEquals(sizes, github.accepted.stream().map(w -> w.comments().size()).toList());
        List<CommentsPosted.PostedInline> threads = new ArrayList<>();
        List<String> all = new ArrayList<>();
        for (int i = 0; i < sizes.size(); i++) {
            Write write = github.accepted.get(i);
            verifyPage(write, i + 1);
            if (i > 0) assertFalse(write.at().isBefore(github.accepted.get(i - 1).at().plusSeconds(60)));
            all.addAll(tags(write.body()));
            for (JsonNode comment : write.comments()) {
                int line = comment.required("line").asInt();
                threads.add(new CommentsPosted.PostedInline(String.valueOf(write.reviewId() * 1000 + line), FILE, line));
                all.addAll(tags(comment.required("body").asText()));
            }
        }
        assertEquals(expected, threads.stream().map(CommentsPosted.PostedInline::line).toList());
        assertEquals(post.findings().findings().stream().flatMap(f -> tags(f.message()).stream()).sorted().toList(),
                all.stream().sorted().toList());
        assertEquals(new CommentsPosted(post.reviewId(), 412, HEAD, "review:701", threads, List.of(),
                REQUEST_CHANGES, "701", "https://example.invalid/reviews/701", null, post.runToken(), revision), result);
    }

    private void verifyPage(Write write, int part) {
        assertEquals(HEAD, write.payload().required("commit_id").asText());
        assertEquals(part == 1 ? "REQUEST_CHANGES" : "COMMENT", write.payload().required("event").asText());
        assertTrue(write.body().contains("code-spire-part:" + part + " -->"));
        assertTrue(write.body().contains("code-spire-run:" + post.runToken() + " -->"));
        assertEquals(part == 1 ? 1 : 0, Pattern.compile(SUMMARY).matcher(write.body()).results().count());
        assertFalse(write.body().contains("**Verdict:**"));
        assertTrue(write.body().getBytes(UTF_8).length <= 65_000);
        assertTrue(write.comments().size() <= 50);
        for (JsonNode comment : write.comments()) {
            assertEquals(FILE, comment.required("path").asText());
            assertEquals("RIGHT", comment.required("side").asText());
            String body = comment.required("body").asText();
            assertTrue(body.getBytes(UTF_8).length <= 65_000);
            assertEquals(tag(comment.required("line").asInt()), tags(body).getFirst());
        }
    }

    private static List<String> tags(String body) {
        return TAG.matcher(body).results().map(m -> m.group()).toList();
    }

    private static String tag(int id) { return "item" + id + "!"; }

    private static Finding finding(int line, Severity severity, int id) {
        return new Finding(FILE, new LineRange(line, line), severity, tag(id), null);
    }

    private static PostComments command(List<Finding> findings) {
        return new PostComments("review::acme/web#412", REPO, 412, HEAD,
                new ReviewResult(findings, SUMMARY, ModelUsage.of("TEST-model", 1, 1)), null)
                .withVerdict(REQUEST_CHANGES, REQUEST_CHANGES, true).withRunToken(UUID.randomUUID().toString());
    }

    private IntegrationEvent dispatch(int revision) { return dispatch(revision, Crash.NONE); }

    // A fresh worker, client and mapper for every broker delivery. Only PostgreSQL and the forge survive.
    private IntegrationEvent dispatch(int revision, Crash point) {
        ReviewWorker worker = new ReviewWorker();
        worker.mapper = new ObjectMapper();
        worker.scm = clients();
        worker.idempotency = point == Crash.BEFORE_RECEIPT ? interruptedStore() : store;
        worker.postClock = Clock.fixed(github.now, ZoneOffset.UTC);
        List<IntegrationEvent> events = new ArrayList<>();
        worker.results = new ResultsEmitter() {
            @Override public void emit(IntegrationEvent event) {
                if (point == Crash.BEFORE_EMIT) throw new PowerLoss();
                events.add(assertDoesNotThrow(() -> wire.readValue(
                        wire.writerFor(IntegrationEvent.class).writeValueAsBytes(event), IntegrationEvent.class)));
            }
        };
        worker.postComments(post.withDispatchRevision(revision));
        assertEquals(1, events.size());
        return events.getFirst();
    }

    private CommentIdempotencyStore interruptedStore() {
        return new CommentIdempotencyStore() {
            @Override ReviewPartStore parts() {
                return new ReviewPartStore(database, encryptionService) {
                    @Override void save(Key key, String json) {
                        if (!github.accepted.isEmpty()) throw new PowerLoss();
                        super.save(key, json);
                    }
                };
            }
        };
    }

    private boolean open = true;
    private String liveHead = HEAD;

    @Test
    void aClosedOrMovedPullRequestCannotReceiveAResumedWrite() {
        open = false;
        assertFalse(assertInstanceOf(ReviewFailed.class, dispatch(1)).retryable());
        open = true;
        liveHead = "other";
        assertFalse(assertInstanceOf(ReviewFailed.class, dispatch(2)).retryable());
        assertTrue(github.accepted.isEmpty());
    }

    private WorkerScmClients clients() {
        DiffSource source = mock(DiffSource.class);
        PullRequest pr = new PullRequest(REPO, 412, "TEST", "", "topic", "main", liveHead, null, null, open);
        when(source.fetchPullRequest(REPO, 412)).thenReturn(pr);
        when(source.fetchDiff(REPO, 412, HEAD)).thenReturn(new Diff(HEAD, UnifiedDiffParser.parse(DIFF), false));
        return new WorkerScmClients() {
            @Override public Clients forCommand(ActionCommand command) { return new Clients(source, github.sink()); }
        };
    }
}
