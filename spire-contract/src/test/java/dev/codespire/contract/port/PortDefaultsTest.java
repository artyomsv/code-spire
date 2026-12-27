package dev.codespire.contract.port;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PortDefaultsTest {

    private final RepoRef repo = new RepoRef("ws", "repo");

    @Test
    void diffSourceCompareDefaultsToUnavailable() {
        DiffSource source = new DiffSource() {
            @Override public ScmType type() { return ScmType.GITHUB; }
            // apiHost has no default on purpose — see its javadoc; every implementor answers.
            @Override public String apiHost() { return "api.example.invalid"; }
            @Override public dev.codespire.contract.scm.PullRequest fetchPullRequest(RepoRef r, long id) { return null; }
            @Override public dev.codespire.contract.scm.Diff fetchDiff(RepoRef r, long id, String commit) { return null; }
        };
        assertNull(source.fetchCompareDiff(repo, "aaa", "bbb"));
        assertEquals(java.util.Optional.empty(), source.fetchChangedFiles(repo, "aaa", "bbb"),
                "a provider that cannot list the changed files never says that nothing changed");
        assertEquals(java.util.List.of(), source.listFilesOnBranch(repo, "main", ".codespire.d"),
                "a provider that cannot list a folder reports no rule files");
    }

    /** artyomsv/code-spire#655: a forge that cannot say what blocks a merge says that nothing was read, never "nothing blocks". */
    @Test
    void aLanderThatCannotSayWhatBlocksReportsEveryRuleUnread() {
        PullRequestLander.MergeBlocks blocks = new PullRequestLander() {}.blocks(repo, 1L, null);
        assertEquals(java.util.List.of(), blocks.found());
        assertEquals(java.util.List.of(PullRequestLander.BlockRule.values()), blocks.unread());
    }

    /** artyomsv/code-spire#777: "cannot list" is its own answer, never an empty list that would end every review. */
    @Test
    void aLanderThatCannotListOpenPullRequestsSaysSo() {
        PullRequestLander lander = new PullRequestLander() {};
        assertEquals(PullRequestLander.OpenPullRequests.Answer.UNSUPPORTED, lander.openPullRequests(repo).answer());
        assertThrows(UnsupportedOperationException.class, () -> lander.phaseOf(repo, 1L));
    }

    @Test
    void onlyAMergeOrTheWordClosedEndsAPullRequest() {
        assertEquals(PullRequestLander.PullRequestPhase.MERGED, PullRequestLander.PullRequestPhase.of("closed", true));
        assertEquals(PullRequestLander.PullRequestPhase.CLOSED, PullRequestLander.PullRequestPhase.of("CLOSED", false));
        assertEquals(PullRequestLander.PullRequestPhase.OPEN, PullRequestLander.PullRequestPhase.of("open", false));
        assertEquals(PullRequestLander.PullRequestPhase.UNKNOWN, PullRequestLander.PullRequestPhase.of("", false));
        assertEquals(PullRequestLander.PullRequestPhase.UNKNOWN, PullRequestLander.PullRequestPhase.of(null, false));
    }

    @Test
    void commentSinkResolveDefaultsToUnsupportedAndUpdateThrows() {
        CommentSink sink = new CommentSink() {
            @Override public ScmType type() { return ScmType.BITBUCKET_CLOUD; }
            @Override public dev.codespire.contract.scm.CommentRef postSummary(RepoRef r, long id, String b) { return null; }
            @Override public dev.codespire.contract.scm.CommentRef postInline(RepoRef r, long id,
                    String headCommit, dev.codespire.contract.scm.InlineAnchor a, String b) { return null; }
            @Override public dev.codespire.contract.scm.CommentRef replyInThread(RepoRef r, long id, ThreadRef t, String b) { return null; }
            @Override public dev.codespire.contract.scm.Author getPullRequestAuthor(RepoRef r, long id) { return null; }
        };
        assertEquals(CommentSink.ThreadResolution.UNSUPPORTED,
                sink.resolveThread(repo, 1L, new ThreadRef("t")));
        assertThrows(UnsupportedOperationException.class,
                () -> sink.updateComment(repo, 1L, new ThreadRef("c1"), "body"));
    }
}
