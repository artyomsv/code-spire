package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.CommentKind;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.diff.Anchors;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Comments that are posted one by one end in time for the command's acknowledgement (artyomsv/code-spire#721). */
class SingleCommentsTest {

    private static final InlineAnchor ANCHOR = Anchors.resolveLine(UnifiedDiffParser.parse("""
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,1 +1,1 @@
            -old1
            +new1
            """), "src/A.java", 1, 1).orElseThrow(() -> new AssertionError("no anchor in the test diff"));

    private long now = 1_000;
    private int posts;

    @Test
    void noCommentStartsAfterTheTimeAndTheTimeRunsFromTheFirst() {
        SingleComments single = single(() -> { });
        now += Duration.ofHours(1).toNanos();
        assertEquals("TEST-1", single.post(ANCHOR, "TEST"), "the time before the first does not count");
        now += Duration.ofMillis(LlmTimeoutBudget.ONE_BY_ONE_MS).toNanos();
        assertEquals("TEST-2", single.post(ANCHOR, "TEST"));
        now++;
        assertNull(single.post(ANCHOR, "TEST"));
        assertEquals(2, posts);
    }

    @Test
    void aFailedCommentDoesNotStopTheNext() {
        Deque<RuntimeException> failures = new ArrayDeque<>();
        failures.add(new IllegalStateException("TEST failure"));
        SingleComments single = single(() -> {
            if (!failures.isEmpty()) {
                throw failures.pop();
            }
        });
        assertNull(single.post(ANCHOR, "TEST"));
        assertEquals("TEST-1", single.post(ANCHOR, "TEST"));
    }

    private SingleComments single(Runnable before) {
        return new SingleComments("TEST-review", (anchor, body) -> {
            before.run();
            String id = "TEST-" + ++posts;
            return new CommentRef(id, new ThreadRef(id), CommentKind.INLINE);
        }, () -> now);
    }
}
