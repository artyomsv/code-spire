package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which patches a round sends the model (round-aware re-review, slice 2; review of PR #535): the pull request's own
 * hunks that changed since the prior head, and nothing at all when that change is not all the pull request's own.
 */
class DeltaPatchesTest {

    private static final String A_SINCE_PRIOR = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,1 +1,2 @@
             one
            +TEST pull request line
            """;

    private static final String B_FROM_TARGET = """
            diff --git a/src/B.java b/src/B.java
            --- a/src/B.java
            +++ b/src/B.java
            @@ -1,1 +1,2 @@
             one
            +TEST target branch line
            """;

    private static final String DELETED = """
            diff --git a/conf/defaults.yml b/conf/defaults.yml
            deleted file mode 100644
            --- a/conf/defaults.yml
            +++ /dev/null
            @@ -1,1 +0,0 @@
            -TEST default
            """;

    private static final String RENAMED = """
            diff --git a/bin/start.sh b/bin/launch.sh
            similarity index 100%
            rename from bin/start.sh
            rename to bin/launch.sh
            """;

    private static List<FilePatch> parse(String diff) {
        return UnifiedDiffParser.parse(diff);
    }

    private static List<FilePatch> sent(String compare, String pullRequest) {
        List<FilePatch> patches = parse(compare);
        return new DeltaPatches(patches, DeltaLines.changedNewLines(patches)).select(parse(pullRequest));
    }

    private static List<String> paths(List<FilePatch> patches) {
        return patches.stream().map(p -> p.newPath() == null ? p.oldPath() : p.newPath()).toList();
    }

    private static String text(FilePatch patch) {
        return patch.hunks().stream().flatMap(h -> h.lines().stream()).map(DiffLine::content).toList().toString();
    }

    @Test
    void aChangeThatIsAllThePullRequestsOwnIsSent() {
        assertEquals(List.of("src/A.java"), paths(sent(A_SINCE_PRIOR, A_SINCE_PRIOR)));
    }

    /** No compare patches: the forge did not confirm the ancestry, so there is nothing to send. */
    @Test
    void noComparePatchesSendNothing() {
        assertEquals(List.of(), new DeltaPatches(List.of(), java.util.Map.of()).select(parse(A_SINCE_PRIOR)));
    }

    /** A push that merged the target branch: its file is outside the pull request's diff, so the whole change is read. */
    @Test
    void aCompareFileOutsideThePullRequestSendsNothing() {
        assertEquals(List.of(), sent(A_SINCE_PRIOR + B_FROM_TARGET, A_SINCE_PRIOR));
    }

    /** A target change beside the pull request's own in one file is outside its diff too. */
    @Test
    void aTargetHunkBesideThePullRequestsOwnSendsNothing() {
        String twoHunks = A_SINCE_PRIOR + """
                @@ -100,1 +101,2 @@
                 hundred
                +TEST target branch line
                """;
        assertEquals(List.of(), sent(twoHunks, A_SINCE_PRIOR));
    }

    /**
     * The scenario of the review: round 2 restores a helper to the target's version (it leaves the pull request diff)
     * and edits a README. The caller that needed the helper is unchanged, so only the whole change can show it.
     */
    @Test
    void anUndoneChangeOfThePullRequestSendsNothing() {
        String compare = """
                diff --git a/src/Helper.java b/src/Helper.java
                --- a/src/Helper.java
                +++ b/src/Helper.java
                @@ -3,1 +3,1 @@
                -TEST changed in round 1
                +TEST the target's version
                diff --git a/README.md b/README.md
                --- a/README.md
                +++ b/README.md
                @@ -1,1 +1,2 @@
                 TEST readme
                +TEST readme line
                """;
        String pullRequest = """
                diff --git a/src/Caller.java b/src/Caller.java
                --- a/src/Caller.java
                +++ b/src/Caller.java
                @@ -1,1 +1,2 @@
                 TEST caller
                +TEST needs the round 1 helper
                diff --git a/README.md b/README.md
                --- a/README.md
                +++ b/README.md
                @@ -1,1 +1,2 @@
                 TEST readme
                +TEST readme line
                """;
        assertEquals(List.of(), sent(compare, pullRequest));
    }

    @Test
    void aPullRequestHunkUnchangedSinceThePriorHeadIsNotSent() {
        List<FilePatch> sent = sent(A_SINCE_PRIOR, A_SINCE_PRIOR.replace("+TEST pull request line\n",
                "+TEST pull request line\n@@ -50,1 +51,2 @@\n fifty\n+TEST reviewed in round 1\n"));
        assertEquals(1, sent.getFirst().hunks().size());
        assertTrue(text(sent.getFirst()).contains("TEST pull request line"));
        assertFalse(text(sent.getFirst()).contains("TEST reviewed in round 1"));
    }

    /** A file deleted since the prior head explains a caller's change, so it is sent. */
    @Test
    void aFileDeletedSinceThePriorHeadIsSent() {
        assertEquals(List.of("src/A.java", "conf/defaults.yml"),
                paths(sent(A_SINCE_PRIOR + DELETED, A_SINCE_PRIOR + DELETED)));
    }

    @Test
    void aFileDeletedBeforeThePriorHeadIsNotSent() {
        assertEquals(List.of("src/A.java"), paths(sent(A_SINCE_PRIOR, A_SINCE_PRIOR + DELETED)));
    }

    /** A pure rename since the prior head has no changed line, and is still sent: the new path can break a launch. */
    @Test
    void aRenameSinceThePriorHeadIsSent() {
        assertEquals(List.of("src/A.java", "bin/launch.sh"),
                paths(sent(A_SINCE_PRIOR + RENAMED, A_SINCE_PRIOR + RENAMED)));
    }

    /**
     * Review of PR #535: the pull request added the file in round 1 and renames it in round 2. Its diff shows an added
     * file, not the rename, so the change is not all its own and the whole change is read.
     */
    @Test
    void aRenameThePullRequestDiffDoesNotShowSendsNothing() {
        String addedUnderTheNewName = """
                diff --git a/bin/launch.sh b/bin/launch.sh
                new file mode 100755
                --- /dev/null
                +++ b/bin/launch.sh
                @@ -0,0 +1,1 @@
                +TEST launch
                """;
        assertEquals(List.of(), sent(A_SINCE_PRIOR + RENAMED, A_SINCE_PRIOR + addedUnderTheNewName));
    }

    @Test
    void aRenameBeforeThePriorHeadIsNotSent() {
        assertEquals(List.of("src/A.java"), paths(sent(A_SINCE_PRIOR, A_SINCE_PRIOR + RENAMED)));
    }
}
