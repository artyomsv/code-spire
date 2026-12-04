package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.fail;

/** The inter-head diff tells a blank compare (nothing changed) from a failed one (prior head gone). */
class InterHeadDiffTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final String HEAD = "2222222222222222222222222222222222222222";
    private static final ReconcileSteps.ReviewAt AT = new ReconcileSteps.ReviewAt(new RepoRef("TEST-WS", "TEST-REPO"),
            7L, HEAD);

    private static DiffSource comparing(Supplier<String> compare) {
        return new DiffSource() {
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

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                return compare.get();
            }
        };
    }

    @Test
    void noPriorHeadIsNotBounded() {
        assertInstanceOf(InterHeadDiff.NotBounded.class, InterHeadDiff.fetch(comparing(() -> fail("no fetch")), AT,
                null));
    }

    @Test
    void theSameHeadNeedsNoCompare() {
        InterHeadDiff same = InterHeadDiff.fetch(comparing(() -> fail("no fetch for the same head")), AT, HEAD);
        assertEquals(new InterHeadDiff.SameHead(HEAD), same);
    }

    @Test
    void aBlankCompareIsTheSameHeadNotAnUnreachableOne() {
        assertEquals(new InterHeadDiff.SameHead(PRIOR), InterHeadDiff.fetch(comparing(() -> "  \n"), AT, PRIOR));
    }

    @Test
    void aProviderThatCannotCompareIsUnreachable() {
        assertEquals(new InterHeadDiff.Unreachable(PRIOR), InterHeadDiff.fetch(comparing(() -> null), AT, PRIOR));
    }

    @Test
    void aFailedCompareIsUnreachable() {
        InterHeadDiff gone = InterHeadDiff.fetch(comparing(() -> {
            throw new IllegalStateException("TEST 404: the prior head is gone");
        }), AT, PRIOR);
        assertEquals(new InterHeadDiff.Unreachable(PRIOR), gone);
    }

    @Test
    void aCompareWithContentListsItsChangedLines() {
        InterHeadDiff changed = InterHeadDiff.fetch(comparing(() -> """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 one
                +two
                """), AT, PRIOR);
        InterHeadDiff.Changed lines = assertInstanceOf(InterHeadDiff.Changed.class, changed);
        assertEquals(java.util.Set.of(2), lines.newLines().get("src/A.java"));
    }
}
