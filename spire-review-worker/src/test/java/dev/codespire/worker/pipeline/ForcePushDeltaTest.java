package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The change since the last reviewed head through a force push (docs/superpowers/specs/2026-12-16-force-push-delta-design.md). */
class ForcePushDeltaTest {

    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String PRIOR = "aaa1111111111111111111111111111111111111";
    private static final String HEAD = "bbb2222222222222222222222222222222222222";
    private static final String TARGET = "ba5e000000000000000000000000000000000001";
    private static final InterHeadDiff.Unreachable REWRITTEN = new InterHeadDiff.Unreachable(PRIOR, true);

    private static final String A_THEN = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,3 +1,4 @@
             one
             two
            +new
             three
            @@ -20,2 +21,3 @@
             twenty
            +later
             twenty-one
            """;
    private static final String A_NOW = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,3 +1,4 @@
             one
             two
            +NEW
             three
            @@ -20,2 +21,3 @@
             twenty
            +later
             twenty-one
            """;
    private static final String B_ADDED = """
            diff --git a/src/B.java b/src/B.java
            new file mode 100644
            --- /dev/null
            +++ b/src/B.java
            @@ -0,0 +1,1 @@
            +b
            """;
    private static final String C_DELETED = """
            diff --git a/src/C.java b/src/C.java
            deleted file mode 100644
            --- a/src/C.java
            +++ /dev/null
            @@ -1,1 +0,0 @@
            -c
            """;

    private final InMemoryIdempotency store = new InMemoryIdempotency();
    private final List<String> compares = new ArrayList<>();
    private Supplier<String> then = () -> A_THEN;

    private final DiffSource forge = new DiffSource() {
        @Override
        public String fetchCompareDiff(RepoRef repo, String base, String head) {
            compares.add(base + "..." + head);
            return then.get();
        }

        @Override
        public ScmType type() {
            return ScmType.GITHUB;
        }

        @Override
        public String apiHost() {
            return "api.example.invalid";
        }

        @Override
        public PullRequest fetchPullRequest(RepoRef repo, long prId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Diff fetchDiff(RepoRef repo, long prId, String commit) {
            throw new UnsupportedOperationException();
        }
    };

    private ForcePushDelta delta() {
        return new ForcePushDelta(store, forge, new ReviewBase.Target(REVIEW_ID, REPO, null));
    }

    private void storeTarget() {
        store.markPosted(REVIEW_ID, PRIOR, ReviewBase.KEY, TARGET);
    }

    private static List<FilePatch> parse(String... files) {
        return UnifiedDiffParser.parse(String.join("", files));
    }

    @Test
    void anEditThroughAForcePushIsTheOnlyChangedLine() {
        storeTarget();

        InterHeadDiff.Changed changed = assertInstanceOf(InterHeadDiff.Changed.class,
                delta().recover(REWRITTEN, parse(A_NOW)));

        assertEquals(Map.of("src/A.java", Set.of(3)), changed.newLines());
        assertTrue(changed.cut() && changed.rewritten());
        assertEquals(1, changed.patches().getFirst().hunks().size(), "only the hunk that changed is sent");
        assertEquals(List.of(TARGET + "..." + PRIOR), compares, "the pull request as reviewed, from its stored base");
    }

    @Test
    void aPureRebaseChangesNothingAndSendsNothing() {
        storeTarget();

        InterHeadDiff.Changed changed = assertInstanceOf(InterHeadDiff.Changed.class,
                delta().recover(REWRITTEN, parse(A_THEN)));

        assertEquals(Map.of(), changed.newLines());
        assertEquals(List.of(), changed.patches(), "nothing to send: the round reads the whole change");
    }

    @Test
    void aNewFileIsWholeAndSentWhole() {
        InterHeadDiff.Changed changed = ForcePushDelta.interdiff(PRIOR, parse(A_THEN), parse(A_THEN, B_ADDED));

        assertSame(DeltaLines.WHOLE_FILE, changed.newLines().get("src/B.java"));
        assertEquals("src/B.java", changed.patches().getFirst().newPath());
    }

    /** Review of the design: a deletion holds no new line, and must still reach the model. */
    @Test
    void aFileTheForcePushDeletedIsSentWhole() {
        InterHeadDiff.Changed changed = ForcePushDelta.interdiff(PRIOR, parse(A_THEN), parse(A_THEN, C_DELETED));

        assertEquals(1, changed.patches().size());
        assertEquals("src/C.java", changed.patches().getFirst().oldPath());
    }

    @Test
    void aDeletionMadeBeforeTheForcePushIsNotSentAgain() {
        InterHeadDiff.Changed changed = ForcePushDelta.interdiff(PRIOR, parse(A_THEN, C_DELETED),
                parse(A_NOW, C_DELETED));

        assertEquals(List.of("src/A.java"), changed.patches().stream().map(FilePatch::newPath).toList());
    }

    @Test
    void aFileThatLeftThePullRequestSendsNothing() {
        InterHeadDiff.Changed changed = ForcePushDelta.interdiff(PRIOR, parse(A_THEN, B_ADDED), parse(A_NOW));

        assertEquals(Map.of("src/A.java", Set.of(3)), changed.newLines(), "the bound is kept");
        assertEquals(List.of(), changed.patches(), "the round reads the whole change");
    }

    @Test
    void anOrdinaryUnreachableIsNotRecovered() {
        storeTarget();
        InterHeadDiff.Unreachable failed = new InterHeadDiff.Unreachable(PRIOR);

        assertSame(failed, delta().recover(failed, parse(A_NOW)));
        assertEquals(List.of(), compares);
    }

    @Test
    void noStoredTargetHeadIsNotRecovered() {
        assertSame(REWRITTEN, delta().recover(REWRITTEN, parse(A_NOW)));
        assertEquals(List.of(), compares, "a branch name is never compared");
    }

    @Test
    void anUnknownDiffNowIsNotRecovered() {
        storeTarget();

        assertSame(REWRITTEN, delta().recover(REWRITTEN, (List<FilePatch>) null));
        assertSame(REWRITTEN, delta().recover(REWRITTEN, List.of()));
        assertSame(REWRITTEN, delta().recover(REWRITTEN, new Diff(PRIOR, parse(A_NOW), false), HEAD),
                "a diff of another head");
        assertSame(REWRITTEN, delta().recover(REWRITTEN, new Diff(HEAD, parse(A_NOW), true), HEAD), "a cut diff");
    }

    @Test
    void aDiffThenThatCannotBeReadWholeIsNotRecovered() {
        storeTarget();
        then = () -> null;
        assertSame(REWRITTEN, delta().recover(REWRITTEN, parse(A_NOW)));

        then = () -> "<html>TEST proxy page</html>";
        assertSame(REWRITTEN, delta().recover(REWRITTEN, parse(A_NOW)));

        then = () -> A_THEN.replace("+later\n twenty-one\n", "+later"); // a hunk cut short, as a cut response ends
        assertSame(REWRITTEN, delta().recover(REWRITTEN, parse(A_NOW)));

        then = () -> {
            throw new IllegalStateException("TEST 404: the prior head is gone");
        };
        assertSame(REWRITTEN, delta().recover(REWRITTEN, parse(A_NOW)));
    }

    @Test
    void aUsableDiffNowOfThisHeadIsRecovered() {
        storeTarget();

        assertInstanceOf(InterHeadDiff.Changed.class,
                delta().recover(REWRITTEN, new Diff(HEAD, parse(A_NOW), false), HEAD));
    }
}
