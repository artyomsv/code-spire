package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Whether a move of the base branch is a reason to merge it again (artyomsv/code-spire#754). */
class WorkBaseMoveTest {
    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final WorkBaseMove.Move MOVE = new WorkBaseMove.Move("TEST-merged", "TEST-tip", "TEST-head");
    private static final String BASE_MOVE = "TEST-merged...TEST-tip";
    private static final String DROPPED = "TEST-tip...TEST-merged";
    private static final String PULL_REQUEST = "TEST-tip...TEST-head";

    /** Answers by range; a range without an answer is a failed read. */
    private static final class Fake implements DiffSource {
        private final Map<String, Optional<Set<String>>> answers;
        private final List<String> reads = new ArrayList<>();

        private Fake(Map<String, Optional<Set<String>>> answers) { this.answers = answers; }

        @Override public Optional<Set<String>> fetchChangedPaths(RepoRef repo, String base, String head) {
            assertEquals(REPO, repo);
            String range = base + "..." + head;
            reads.add(range);
            if (!answers.containsKey(range)) throw new IllegalStateException("TEST forge away");
            return answers.get(range);
        }

        @Override public ScmType type() { throw new AssertionError(); }
        @Override public String apiHost() { throw new AssertionError(); }
        @Override public PullRequest fetchPullRequest(RepoRef repo, long pr) { throw new AssertionError(); }
        @Override public Diff fetchDiff(RepoRef repo, long pr, String sha) { throw new AssertionError(); }
    }

    private static boolean touches(Optional<Set<String>> moved, Optional<Set<String>> changed) {
        return WorkBaseMove.touches(new Fake(Map.of(BASE_MOVE, moved, DROPPED, Optional.of(Set.of()), PULL_REQUEST, changed)), REPO, MOVE);
    }

    @Test void aSharedFileTouches() {
        assertTrue(touches(Optional.of(Set.of("a", "shared")), Optional.of(Set.of("shared", "b"))));
    }

    @Test void otherFilesDoNotTouch() {
        assertFalse(touches(Optional.of(Set.of("a")), Optional.of(Set.of("b"))));
    }

    /** The port gives a renamed file under both names, so its old name meets a change of the old file. */
    @Test void aRenamedFileTouchesUnderItsOldName() {
        assertTrue(touches(Optional.of(Set.of("old", "new")), Optional.of(Set.of("old"))));
    }

    @Test void aListThatIsNotWholeTouches() {
        assertTrue(touches(Optional.empty(), Optional.of(Set.of("b"))));
        assertTrue(touches(Optional.of(Set.of("a")), Optional.empty()));
    }

    /** The base was reset to an older commit: nothing was added, and a change of the pull request's file is gone. */
    @Test void aFileThatAResetDroppedTouches() {
        Fake reset = new Fake(Map.of(BASE_MOVE, Optional.of(Set.of()), DROPPED, Optional.of(Set.of("shared")), PULL_REQUEST, Optional.of(Set.of("shared"))));
        assertTrue(WorkBaseMove.touches(reset, REPO, MOVE));
        assertTrue(WorkBaseMove.touches(new Fake(Map.of(BASE_MOVE, Optional.of(Set.of("a")), DROPPED, Optional.empty())), REPO, MOVE));
    }

    @Test void aMoveWithoutFilesNeedsNoReadOfThePullRequest() {
        Fake source = new Fake(Map.of(BASE_MOVE, Optional.of(Set.of()), DROPPED, Optional.of(Set.of())));
        assertFalse(WorkBaseMove.touches(source, REPO, MOVE));
        assertEquals(List.of(BASE_MOVE, DROPPED), source.reads);
    }

    @Test void aFailedReadIsNoAnswer() {
        assertThrows(IllegalStateException.class, () -> WorkBaseMove.touches(new Fake(Map.of()), REPO, MOVE));
        Fake half = new Fake(Map.of(BASE_MOVE, Optional.of(Set.of("a")), DROPPED, Optional.of(Set.of())));
        assertThrows(IllegalStateException.class, () -> WorkBaseMove.touches(half, REPO, MOVE));
    }
}
