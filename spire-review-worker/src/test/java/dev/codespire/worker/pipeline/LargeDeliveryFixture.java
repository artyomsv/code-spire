package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent;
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
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.io.IOException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static dev.codespire.contract.review.ReviewVerdict.REQUEST_CHANGES;
import static dev.codespire.contract.review.Severity.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

abstract class LargeDeliveryFixture {
    static final RepoRef REPO = new RepoRef("acme", "web");
    static final String HEAD = "cafe123";
    static final String FILE = "src/New.java";
    static final String SUMMARY = "TEST-round-summary";
    static final Pattern TAG = Pattern.compile("item[0-9]+!");
    static final String DIFF = """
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
    RecordingReviewServer github;
    PostComments post;
    List<Integer> expected;
    enum Crash { BEFORE_RECEIPT, BEFORE_EMIT, NONE }
    static final class PowerLoss extends Error {}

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

    static List<String> tags(String body) {
        return TAG.matcher(body).results().map(m -> m.group()).toList();
    }

    static String tag(int id) { return "item" + id + "!"; }

    static Finding finding(int line, Severity severity, int id) {
        return new Finding(FILE, new LineRange(line, line), severity, tag(id), null);
    }

    static PostComments command(List<Finding> findings) {
        return new PostComments("review::acme/web#412", REPO, 412, HEAD,
                new ReviewResult(findings, SUMMARY, ModelUsage.of("TEST-model", 1, 1)), null)
                .withVerdict(REQUEST_CHANGES, REQUEST_CHANGES, true).withRunToken(UUID.randomUUID().toString());
    }

    IntegrationEvent dispatch(int revision) { return dispatch(revision, Crash.NONE); }

    // A fresh worker, client and mapper for every broker delivery. Only PostgreSQL and the forge survive.
    IntegrationEvent dispatch(int revision, Crash point) {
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

    CommentIdempotencyStore interruptedStore() {
        return new CommentIdempotencyStore() {
            @Override public String payload(String id, String head, String key) {
                return store.payload(id, head, key);
            }
            @Override public java.util.Map<String, String> postedFor(String id, String head) {
                return store.postedFor(id, head);
            }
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

    boolean open = true;
    String liveHead = HEAD;

    WorkerScmClients clients() {
        DiffSource source = mock(DiffSource.class);
        PullRequest pr = new PullRequest(REPO, 412, "TEST", "", "topic", "main", liveHead, null, null, open);
        when(source.fetchPullRequest(REPO, 412)).thenReturn(pr);
        when(source.fetchDiff(REPO, 412, HEAD)).thenReturn(new Diff(HEAD, UnifiedDiffParser.parse(DIFF), false));
        return new WorkerScmClients() {
            @Override public Clients forCommand(ActionCommand command) { return new Clients(source, github.sink()); }
        };
    }
}
