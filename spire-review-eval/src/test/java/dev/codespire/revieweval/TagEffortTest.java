package dev.codespire.revieweval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A resumed tag must not mix reasoning efforts: score.mjs pools a tag's files into one score. */
class TagEffortTest {

    private static final String HEAD_FILE = "1-0123456-1.json";

    @TempDir
    Path runsDir;

    private void write(String name, String replay) throws IOException {
        Files.writeString(runsDir.resolve(name), "{\"summary\": \"TEST\", \"findings\": [], \"replay\": " + replay
                + "}\n");
    }

    @Test
    void refusesAHeadFileAtAnotherEffortBeforeAnyCall() throws IOException {
        write(HEAD_FILE, "{\"path\": \"api\", \"reasoningEffort\": \"medium\"}");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> TagEffort.refuseMixed(runsDir, "high"));

        assertTrue(refused.getMessage().contains(HEAD_FILE), refused.getMessage());
        assertTrue(refused.getMessage().contains("REVIEW_EVAL_TAG"), refused.getMessage());
        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, "medium"));
    }

    @Test
    void aRecordedNoneMatchesOnlyARunThatSendsNone() throws IOException {
        write(HEAD_FILE, "{\"path\": \"api\", \"reasoningEffort\": null}");

        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, null));
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, "high"));
    }

    /**
     * Review of PR #511: an API replay from before the field existed names no effort, and score.mjs refuses it beside
     * a recorded one, so a resumed run could only buy answers that cannot be scored with it.
     */
    @Test
    void refusesAnApiReplayThatRecordsNoEffort() throws IOException {
        write(HEAD_FILE, "{\"path\": \"api\"}");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> TagEffort.refuseMixed(runsDir, "medium"));

        assertTrue(refused.getMessage().contains("records no reasoning effort"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, null));
    }

    /** A harness answer has no replay block: its effort cannot be established, so even the catalog's is refused. */
    @Test
    void refusesAFileWithoutApiReplayProvenance() throws IOException {
        Files.writeString(runsDir.resolve(HEAD_FILE), "{\"summary\": \"TEST\", \"findings\": []}\n");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> TagEffort.refuseMixed(runsDir, "medium"));

        assertTrue(refused.getMessage().contains(HEAD_FILE), refused.getMessage());
        assertTrue(refused.getMessage().contains("not an API replay"), refused.getMessage());
        assertTrue(refused.getMessage().contains("REVIEW_EVAL_TAG"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, null));
    }

    /** A replay block that does not say it is an API replay is of unknown origin. */
    @Test
    void refusesAReplayBlockWithoutTheApiPath() throws IOException {
        write(HEAD_FILE, "{\"reasoningEffort\": \"medium\"}");

        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, "medium"));
    }

    @Test
    void readsOnlyHeadFilesAndAcceptsANewTag() throws IOException {
        write("1-0123456-1.matches.json", "{\"reasoningEffort\": \"low\"}");

        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, "high"));
        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir.resolve("TEST-new-tag"), "high"));
    }
}
