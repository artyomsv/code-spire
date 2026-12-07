package dev.codespire.revieweval;

import dev.codespire.revieweval.HeadSelection.EvalHead;
import dev.codespire.revieweval.HeadSelection.EvalSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeadSelectionTest {

    private static final String BASE = "b".repeat(40);
    private static final String HEAD_A = "a".repeat(40);
    private static final String HEAD_C = "c".repeat(40);
    private static final String HEAD_D = "d".repeat(40);

    /** score.mjs's REPLAY_FILE: the only names it reads as a head replay. */
    private static final Pattern SCORED_NAME = Pattern.compile("^(\\d+)-([0-9a-f]+)-(\\d+)\\.json$");

    private static List<EvalSet> sets() {
        // Out of order on purpose: the run goes by pull request number.
        return List.of(new EvalSet(20, "master", BASE, List.of(HEAD_D)),
                new EvalSet(10, "master", BASE, List.of(HEAD_C, HEAD_A)));
    }

    private static List<String> heads(List<EvalHead> selected) {
        return selected.stream().map(EvalHead::head).toList();
    }

    @Test
    void replaysEveryHeadInPullRequestThenReviewOrder() {
        List<EvalHead> selected = HeadSelection.select(sets(), Set.of(), head -> false);

        assertEquals(List.of(HEAD_C, HEAD_A, HEAD_D), heads(selected));
        assertEquals(10, selected.getFirst().pr());
    }

    @Test
    void leavesOutAHeadWhoseFileExistsSoAStoppedRunResumes() {
        List<EvalHead> selected = HeadSelection.select(sets(), Set.of(), head -> head.head().equals(HEAD_C));

        assertEquals(List.of(HEAD_A, HEAD_D), heads(selected));
    }

    @Test
    void replaysOnlyThePullRequestsAskedFor() {
        assertEquals(List.of(HEAD_D), heads(HeadSelection.select(sets(), Set.of(20L), head -> false)));
    }

    @Test
    void refusesAPullRequestTheSetDoesNotHold() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> HeadSelection.select(sets(), Set.of(10L, 99L), head -> false));

        assertTrue(refused.getMessage().contains("99"), refused.getMessage());
    }

    @Test
    void namesTheFileAsScoreReadsIt() {
        EvalHead head = new EvalHead(456, "master", BASE, HEAD_A);

        assertEquals("456-aaaaaaa-1.json", head.outputName());
        assertTrue(SCORED_NAME.matcher(head.outputName()).matches());
    }

    @Test
    void refusesAHeadThatIsNotACommitId() {
        assertThrows(IllegalArgumentException.class,
                () -> new EvalSet(10, "master", BASE, List.of("--upload-pack=TEST")));
    }

    @Test
    void readsTheSetFilesOfAFolder(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("10.json"), "{\"pr\": 10, \"baseRefName\": \"master\", \"base\": \"" + BASE
                + "\", \"heads\": [\"" + HEAD_A + "\"], \"findings\": [], \"issues\": []}");
        Files.writeString(dir.resolve("notes.txt"), "TEST not a set file");

        List<EvalSet> sets = HeadSelection.readAll(dir);

        assertEquals(List.of(new EvalSet(10, "master", BASE, List.of(HEAD_A))), sets);
    }
}
