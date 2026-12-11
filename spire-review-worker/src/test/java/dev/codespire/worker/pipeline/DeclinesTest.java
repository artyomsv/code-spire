package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.RepositoryPermissionSource;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.RepositoryPermission;
import dev.codespire.contract.scm.ThreadMessage;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadResolvedBy;
import dev.codespire.contract.scm.ThreadTranscript;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round-aware re-review, slice 3: who declined a finding, as the worker sees it, and that a BLOCKER stays open. */
class DeclinesTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String BOT = "TEST-bot";
    private static final PriorFinding MAJOR = new PriorFinding("src/A.java", 4, Severity.MAJOR, "TEST leak", "t-1");
    private static final PriorFinding BLOCKER = new PriorFinding("src/B.java", 9, Severity.BLOCKER, "TEST hole", "t-2");

    /** Every id but {@code TEST-reader} can push. */
    private static final RepositoryPermissionSource PERMISSIONS = (repository, id) -> new RepositoryPermission(
            "TEST-reader".equals(id) ? RepositoryPermission.State.CANNOT_PUSH : RepositoryPermission.State.CAN_PUSH,
            "TEST");

    private static ReplyTrust trust() {
        return new ReplyTrust(PERMISSIONS, REPO, BOT);
    }

    private static FindingVerdict acknowledged(PriorFinding finding) {
        return new FindingVerdict(finding.threadRef(), finding.path(), finding.line(),
                FindingVerdict.Status.ACKNOWLEDGED, "TEST by design");
    }

    private static Map<String, ThreadTranscript> replied(String thread, ThreadMessage... messages) {
        return Map.of(thread, new ThreadTranscript(new ThreadRef(thread), "src/A.java", 4, "TEST-sha",
                List.of(messages)));
    }

    @Test
    void aThreadAPersonResolvedIsDeclined() {
        List<FindingVerdict> declined = Declines.resolved(List.of(MAJOR),
                Map.of("t-1", new ThreadResolvedBy("TEST-dev", "dev")), trust());

        assertEquals(List.of(new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.ACKNOWLEDGED,
                Declines.RESOLVED_NOTE, new Decline(Decline.Source.THREAD_RESOLVED, "TEST-dev", "dev"))), declined);
    }

    @Test
    void aThreadTheBotResolvedIsNot() {
        assertEquals(List.of(), Declines.resolved(List.of(MAJOR), Map.of("t-1", new ThreadResolvedBy(BOT, "bot")),
                trust()));
    }

    @Test
    void aResolverWithoutPushAccessIsNot() {
        assertEquals(List.of(), Declines.resolved(List.of(MAJOR),
                Map.of("t-1", new ThreadResolvedBy("TEST-reader", "reader")), trust()));
    }

    @Test
    void aBlockerIsNeverResolvedAway() {
        assertEquals(List.of(), Declines.resolved(List.of(BLOCKER),
                Map.of("t-2", new ThreadResolvedBy("TEST-dev", "dev")), trust()));
    }

    /** Review of PR #538: a person resolved the thread because they fixed it; it stays RESOLVED, not declined. */
    @Test
    void aFixedFindingStaysResolvedThoughAPersonResolvedItsThread() {
        FindingVerdict fixed = new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.RESOLVED, "TEST");
        List<FindingVerdict> resolved = Declines.resolved(List.of(MAJOR),
                Map.of("t-1", new ThreadResolvedBy("TEST-dev", "dev")), trust());

        assertEquals(List.of(fixed), Declines.merged(List.of(fixed), resolved));
    }

    @Test
    void anAcknowledgedBlockerStaysOpen() {
        List<FindingVerdict> verdicts = Declines.backed(List.of(acknowledged(BLOCKER)), List.of(BLOCKER),
                replied("t-2", new ThreadMessage("dev", "TEST by design", false, "TEST-dev")), trust());

        assertEquals(FindingVerdict.Status.STILL_OPEN, verdicts.getFirst().status());
        assertEquals("TEST by design", verdicts.getFirst().note());
        assertNull(verdicts.getFirst().decline());
    }

    @Test
    void anAcknowledgedWithoutAPersonStaysOpen() {
        List<FindingVerdict> verdicts = Declines.backed(List.of(acknowledged(MAJOR)), List.of(MAJOR),
                replied("t-1", new ThreadMessage("bot", "TEST finding", true, BOT),
                        new ThreadMessage("", ReplyTrust.LEFT_OUT, false)), trust());

        assertEquals(FindingVerdict.Status.STILL_OPEN, verdicts.getFirst().status());
    }

    @Test
    void anAcknowledgedMajorNamesWhoDeclinedIt() {
        List<FindingVerdict> verdicts = Declines.backed(List.of(acknowledged(MAJOR)), List.of(MAJOR),
                replied("t-1", new ThreadMessage("bot", "TEST finding", true, BOT),
                        new ThreadMessage("dev", "TEST by design", false, "TEST-dev"),
                        new ThreadMessage("bot", "TEST noted", true, BOT)), trust());

        assertEquals(new Decline(Decline.Source.RECONCILE, "TEST-dev", "dev"), verdicts.getFirst().decline());
        assertEquals(FindingVerdict.Status.ACKNOWLEDGED, verdicts.getFirst().status());
    }

    @Test
    void anotherVerdictIsKeptAsItIs() {
        FindingVerdict resolved = new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.RESOLVED, "TEST");

        assertEquals(List.of(resolved), Declines.backed(List.of(resolved), List.of(MAJOR), Map.of(), trust()));
    }

    @Test
    void aResolvedThreadReplacesTheModelsVerdict() {
        FindingVerdict model = new FindingVerdict("t-1", "src/A.java", 4, FindingVerdict.Status.STILL_OPEN, "TEST");
        List<FindingVerdict> resolved = Declines.resolved(List.of(MAJOR),
                Map.of("t-1", new ThreadResolvedBy("TEST-dev", "dev")), trust());

        assertEquals(resolved, Declines.merged(List.of(model), resolved));
    }

    @Test
    void mayDecideIsFalseForTheBotAndWithoutABotId() {
        assertTrue(trust().mayDecide("TEST-dev"));
        assertFalse(trust().mayDecide(BOT));
        assertFalse(trust().mayDecide("TEST-reader"));
        assertFalse(trust().mayDecide(null));
        assertFalse(new ReplyTrust(PERMISSIONS, REPO, null).mayDecide("TEST-dev"));
    }
}
