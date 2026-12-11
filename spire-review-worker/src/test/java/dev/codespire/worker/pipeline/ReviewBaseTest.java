package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review of PR #535: the delta is read only while the target branch has not moved back since the last review. */
class ReviewBaseTest {

    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String PRIOR = "aaa1111111111111111111111111111111111111";
    private static final String T1 = "ba5e000000000000000000000000000000000001";
    private static final String T0 = "ba5e000000000000000000000000000000000000";

    private final ReviewWorkerTest.InMemoryIdempotency store = new ReviewWorkerTest.InMemoryIdempotency();
    private String targetHead = T1;
    private Optional<Boolean> ancestry = Optional.of(true);

    private final DiffSource forge = new DiffSource() {
        @Override
        public String fetchBranchHead(RepoRef repo, String branch) {
            return targetHead;
        }

        @Override
        public Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
            return ancestry;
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

    private ReviewBase base() {
        return new ReviewBase(store, forge, new ReviewBase.Target(REVIEW_ID, REPO, "main"));
    }

    private static InterHeadDiff.Changed withPatches() {
        List<FilePatch> patches = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 one
                +two
                """);
        return new InterHeadDiff.Changed(PRIOR, Map.of("src/A.java", Set.of(2)), patches, true);
    }

    @Test
    void aTargetHeadThatDidNotMoveKeepsTheDelta() {
        base().remember(PRIOR);

        assertTrue(base().unmovedSince(PRIOR));
        assertEquals(withPatches(), base().limit(withPatches()));
    }

    @Test
    void aTargetHeadThatMovedForwardKeepsTheDelta() {
        targetHead = T0;
        base().remember(PRIOR);
        targetHead = T1;

        assertTrue(base().unmovedSince(PRIOR));
    }

    /** The scenario of the review: the target branch rewound from T1 to T0 while the source still descends from T1. */
    @Test
    void aTargetHeadThatMovedBackReadsTheWholeChange() {
        base().remember(PRIOR);
        targetHead = T0;
        ancestry = Optional.of(false);

        assertFalse(base().unmovedSince(PRIOR));
        InterHeadDiff.Changed limited = assertInstanceOf(InterHeadDiff.Changed.class, base().limit(withPatches()));
        assertEquals(List.of(), limited.patches(), "nothing to send");
        assertEquals(Set.of(2), limited.newLines().get("src/A.java"), "the scope bound is kept");
    }

    @Test
    void aForgeThatCannotSayReadsTheWholeChange() {
        base().remember(PRIOR);
        targetHead = T0;
        ancestry = Optional.empty();

        assertFalse(base().unmovedSince(PRIOR));
    }

    @Test
    void noStoredTargetHeadReadsTheWholeChange() {
        assertFalse(base().unmovedSince(PRIOR));
    }

    @Test
    void aTargetHeadReadFaultStoresNothing() {
        targetHead = "<html>TEST proxy page</html>";
        base().remember(PRIOR);
        targetHead = T1;

        assertFalse(base().unmovedSince(PRIOR));
    }

    @Test
    void theFirstStoredTargetHeadOfAHeadIsKept() {
        base().remember(PRIOR);
        targetHead = T0;
        base().remember(PRIOR);

        assertEquals(T1, store.postedFor(REVIEW_ID, PRIOR).get(ReviewBase.KEY));
    }

    @Test
    void theStoredTargetHeadIsNotAnInlineComment() {
        assertFalse(InlineRecovery.isInline(ReviewBase.KEY));
    }
}
