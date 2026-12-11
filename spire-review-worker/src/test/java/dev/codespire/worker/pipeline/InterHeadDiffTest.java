package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.Optional;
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

    private static final String COMPARE = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,1 +1,2 @@
             one
            +two
            """;

    private static DiffSource comparing(Supplier<String> compare) {
        return comparing(compare, Optional::empty);
    }

    private static DiffSource comparing(Supplier<String> compare, Supplier<Optional<Boolean>> ancestry) {
        return new DiffSource() {
            @Override
            public Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
                return ancestry.get();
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

    /** Review of PR #531: text that parses to no file (a proxy's HTML page) is no compare, never an empty delta. */
    @Test
    void aCompareThatIsNotADiffIsUnreachable() {
        assertEquals(new InterHeadDiff.Unreachable(PRIOR),
                InterHeadDiff.fetch(comparing(() -> "<html>TEST proxy page</html>"), AT, PRIOR));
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

    /** Review of PR #531: a pull request diff of another head cannot limit this head's delta, nor can a cut one. */
    @Test
    void aPullRequestDiffOfAnotherHeadOrCutIsNotUsed() {
        InterHeadDiff changed = new InterHeadDiff.Changed(PRIOR, java.util.Map.of("src/A.java", java.util.Set.of(2)));
        java.util.List<dev.codespire.contract.scm.FilePatch> none = java.util.List.of();

        assertEquals(changed, InterHeadDiff.withinPullRequest(changed, new Diff(PRIOR, none, false), HEAD));
        assertEquals(changed, InterHeadDiff.withinPullRequest(changed, new Diff(HEAD, none, true), HEAD));
        java.util.List<dev.codespire.contract.scm.FilePatch> other = dev.codespire.diff.UnifiedDiffParser.parse("""
                diff --git a/src/B.java b/src/B.java
                --- a/src/B.java
                +++ b/src/B.java
                @@ -1,1 +1,2 @@
                 one
                +two
                """);
        assertEquals(new InterHeadDiff.Changed(PRIOR, java.util.Map.of(), java.util.List.of(), true),
                InterHeadDiff.withinPullRequest(changed, new Diff(HEAD, other, false), HEAD), "this head's diff is used");
    }

    /** Slice 2: the compare's patches ride along, but only a delta cut to the pull request's files may be sent. */
    @Test
    void fetchCarriesThePatchesUncutUntilLimitedToThePullRequest() {
        InterHeadDiff.Changed changed = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.fetch(comparing(() -> COMPARE, () -> Optional.of(true)), AT, PRIOR));
        assertEquals(java.util.List.of("src/A.java"), changed.patches().stream().map(p -> p.newPath()).toList());
        assertEquals(false, changed.cut());
    }

    /** Final review of slice 2: an unconfirmed ancestry still bounds the findings but sends the model no delta. */
    @Test
    void anUnconfirmedAncestryCarriesNoPatches() {
        InterHeadDiff.Changed changed = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.fetch(comparing(() -> COMPARE, Optional::empty), AT, PRIOR));
        assertEquals(java.util.Set.of(2), changed.newLines().get("src/A.java"));
        assertEquals(java.util.List.of(), changed.patches());
    }

    /** Final review of slice 2: a file both sides change on different lines (a target-branch merge) is not sent. */
    @Test
    void withinDropsAFileWhoseChangedLinesAreNotThePullRequests() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> COMPARE, () -> Optional.of(true)), AT, PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -5,1 +5,2 @@
                 five
                +six
                """);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(java.util.List.of(), cut.patches());
    }

    @Test
    void withinKeepsOnlyThePullRequestsFiles() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> COMPARE + """
                diff --git a/src/B.java b/src/B.java
                --- a/src/B.java
                +++ b/src/B.java
                @@ -1,1 +1,2 @@
                 one
                +two
                """, () -> Optional.of(true)), AT, PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse(
                COMPARE);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(true, cut.cut());
        assertEquals(java.util.List.of("src/A.java"), cut.patches().stream().map(p -> p.newPath()).toList());
    }

    private static final String TWO_HUNKS_SINCE_PRIOR = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,1 +1,2 @@
             one
            +TEST pull request line
            @@ -100,1 +101,2 @@
             hundred
            +TEST target branch line
            """;

    /**
     * Review of PR #535: a push that merges a target change near line 100 and adds the pull request's own near line 1
     * sends only the pull request's hunk, taken from its own diff.
     */
    @Test
    void aTargetHunkBesideThePullRequestsOwnInOneFileIsNotSent() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> TWO_HUNKS_SINCE_PRIOR, () -> Optional.of(true)),
                AT, PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 one
                +TEST pull request line
                """);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(1, cut.patches().size());
        String sent = cut.patches().getFirst().hunks().stream().flatMap(h -> h.lines().stream())
                .map(dev.codespire.contract.scm.DiffLine::content).toList().toString();
        assertEquals(true, sent.contains("TEST pull request line"), sent);
        assertEquals(false, sent.contains("TEST target branch line"), sent);
    }

    /** Review of PR #535: of a pull request hunk unchanged since the prior head, nothing is sent. */
    @Test
    void aPullRequestHunkUnchangedSinceThePriorHeadIsNotSent() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> COMPARE, () -> Optional.of(true)), AT, PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 one
                +two
                @@ -50,1 +51,2 @@
                 fifty
                +TEST reviewed in round 1
                """);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(1, cut.patches().getFirst().hunks().size());
        assertEquals(1, cut.patches().getFirst().hunks().getFirst().newStart());
    }

    private static final String DELETED = """
            diff --git a/conf/defaults.yml b/conf/defaults.yml
            deleted file mode 100644
            --- a/conf/defaults.yml
            +++ /dev/null
            @@ -1,1 +0,0 @@
            -TEST default
            """;

    /** Review of PR #535: a file deleted since the prior head explains a caller's change, so it is sent. */
    @Test
    void aFileThePullRequestDeletedSinceThePriorHeadIsSent() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> COMPARE + DELETED, () -> Optional.of(true)), AT,
                PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse(
                COMPARE + DELETED);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(java.util.List.of("src/A.java", "conf/defaults.yml"),
                cut.patches().stream().map(p -> p.newPath() == null ? p.oldPath() : p.newPath()).toList());
    }

    /** A file the pull request deleted before the prior head was reviewed then; it is not sent again. */
    @Test
    void aFileDeletedBeforeThePriorHeadIsNotSent() {
        InterHeadDiff fetched = InterHeadDiff.fetch(comparing(() -> COMPARE, () -> Optional.of(true)), AT, PRIOR);
        java.util.List<dev.codespire.contract.scm.FilePatch> pullRequest = dev.codespire.diff.UnifiedDiffParser.parse(
                COMPARE + DELETED);
        InterHeadDiff.Changed cut = assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.withinPullRequest(fetched, new Diff(HEAD, pullRequest, false), HEAD));
        assertEquals(java.util.List.of("src/A.java"), cut.patches().stream().map(p -> p.newPath()).toList());
    }

    /** Review of PR #531: a pull request diff that parses to no file (a forge's error page) is unknown, not empty. */
    @Test
    void aPullRequestDiffWithNoFileIsNotUsed() {
        InterHeadDiff changed = new InterHeadDiff.Changed(PRIOR, java.util.Map.of("src/A.java", java.util.Set.of(2)));

        assertEquals(changed, InterHeadDiff.withinPullRequest(changed, new Diff(HEAD, java.util.List.of(), false), HEAD));
    }

    /** Review of PR #531: a pull request diff cut inside a hunk would drop a changed line from the delta. */
    @Test
    void aPullRequestDiffWithAShortHunkIsNotUsed() {
        InterHeadDiff changed = new InterHeadDiff.Changed(PRIOR, java.util.Map.of("src/A.java", java.util.Set.of(3)));
        java.util.List<dev.codespire.contract.scm.FilePatch> cut = dev.codespire.diff.UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,3 @@
                 one
                +two""");

        assertEquals(changed, InterHeadDiff.withinPullRequest(changed, new Diff(HEAD, cut, false), HEAD));
    }

    /** Review of PR #531: a compare cut inside a hunk cannot say which lines are unchanged. */
    @Test
    void aCompareWithAShortHunkIsUnreachable() {
        assertEquals(new InterHeadDiff.Unreachable(PRIOR), InterHeadDiff.fetch(comparing(() -> """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,3 @@
                 one
                +two"""), AT, PRIOR));
    }

    /** A force push or a rebase: the compare would read as a delta and is not one (spec §2). */
    @Test
    void aRewrittenHistoryIsUnreachable() {
        InterHeadDiff diff = InterHeadDiff.fetch(comparing(() -> fail("no compare of a rewritten history"),
                () -> Optional.of(false)), AT, PRIOR);
        assertEquals(new InterHeadDiff.Unreachable(PRIOR), diff);
    }

    @Test
    void anAncestorIsCompared() {
        assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.fetch(comparing(() -> COMPARE, () -> Optional.of(true)), AT, PRIOR));
    }

    @Test
    void anUnknownAncestryStillCompares() {
        assertInstanceOf(InterHeadDiff.Changed.class,
                InterHeadDiff.fetch(comparing(() -> COMPARE, Optional::empty), AT, PRIOR));
    }

    @Test
    void aFailedAncestryReadStillCompares() {
        assertInstanceOf(InterHeadDiff.Changed.class, InterHeadDiff.fetch(comparing(() -> COMPARE, () -> {
            throw new IllegalStateException("TEST ancestry read failed");
        }), AT, PRIOR));
    }
}
