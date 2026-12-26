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
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
        private final Map<String, Optional<Map<String, String>>> answers;
        private final List<String> reads = new ArrayList<>();

        private Fake(Map<String, Optional<Map<String, String>>> answers) { this.answers = answers; }

        @Override public Optional<Map<String, String>> fetchChangedFiles(RepoRef repo, String base, String head) {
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

    /** Each file with a content of its own, or nothing when the list is not whole. */
    private static Optional<Map<String, String>> files(String... paths) {
        return Optional.of(Stream.of(paths).collect(Collectors.toMap(path -> path, path -> "TEST-blob-" + path)));
    }

    private static boolean touches(Optional<Map<String, String>> moved, Optional<Map<String, String>> changed) {
        return WorkBaseMove.touches(new Fake(Map.of(BASE_MOVE, moved, DROPPED, files(), PULL_REQUEST, changed)), REPO, MOVE);
    }

    @Test void aSharedFileTouches() {
        assertTrue(touches(files("a", "shared"), files("shared", "b")));
    }

    @Test void otherFilesDoNotTouch() {
        assertFalse(touches(files("a"), files("b")));
    }

    /** The port gives a renamed file under both names, so its old name meets a change of the old file. */
    @Test void aRenamedFileTouchesUnderItsOldName() {
        assertTrue(touches(files("old", "new"), files("old")));
    }

    @Test void aListThatIsNotWholeTouches() {
        assertTrue(touches(Optional.empty(), files("b")));
        assertTrue(touches(files("a"), Optional.empty()));
    }

    /** The base was reset to an older commit: nothing was added, and a change of the pull request's file is gone. */
    @Test void aFileThatAResetDroppedTouches() {
        Fake reset = new Fake(Map.of(BASE_MOVE, files(), DROPPED, files("shared"), PULL_REQUEST, files("shared")));
        assertTrue(WorkBaseMove.touches(reset, REPO, MOVE));
        assertTrue(WorkBaseMove.touches(new Fake(Map.of(BASE_MOVE, files("a"), DROPPED, Optional.empty())), REPO, MOVE));
    }

    /** The change of the pull request's file was picked onto the new base: both sides name it, and it is the same. */
    @Test void aFileThatIsTheSameOnBothTipsDoesNotTouch() {
        Fake picked = new Fake(Map.of(BASE_MOVE, files("shared", "other"), DROPPED, files("shared"), PULL_REQUEST, files("shared")));
        assertFalse(WorkBaseMove.touches(picked, REPO, MOVE));
        Fake another = new Fake(Map.of(BASE_MOVE, files("shared"), DROPPED, Optional.of(Map.of("shared", "TEST-other-content")), PULL_REQUEST, files("shared")));
        assertTrue(WorkBaseMove.touches(another, REPO, MOVE));
    }

    @Test void aMoveWithoutFilesNeedsNoReadOfThePullRequest() {
        Fake source = new Fake(Map.of(BASE_MOVE, files(), DROPPED, files()));
        assertFalse(WorkBaseMove.touches(source, REPO, MOVE));
        assertEquals(List.of(BASE_MOVE, DROPPED), source.reads);
    }

    @Test void aFailedReadIsNoAnswer() {
        assertThrows(IllegalStateException.class, () -> WorkBaseMove.touches(new Fake(Map.of()), REPO, MOVE));
        Fake half = new Fake(Map.of(BASE_MOVE, files("a"), DROPPED, files()));
        assertThrows(IllegalStateException.class, () -> WorkBaseMove.touches(half, REPO, MOVE));
    }
}
