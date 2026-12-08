package dev.codespire.revieweval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
                () -> TagEffort.refuseMixed(runsDir, "high", "medium"));

        assertTrue(refused.getMessage().contains(HEAD_FILE), refused.getMessage());
        assertTrue(refused.getMessage().contains("REVIEW_EVAL_TAG"), refused.getMessage());
        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, "medium", "medium"));
    }

    @Test
    void aRecordedNoneMatchesOnlyARunThatSendsNone() throws IOException {
        write(HEAD_FILE, "{\"path\": \"api\", \"reasoningEffort\": null}");

        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, null, null));
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, "high", null));
    }

    /** A file from before the field existed had no override, so it sent the catalog's effort. */
    @Test
    void aFileWithoutTheFieldCountsAsTheCatalogsEffort() throws IOException {
        write(HEAD_FILE, "{\"path\": \"api\"}");

        assertEquals("medium", TagEffort.recordedEffort(runsDir.resolve(HEAD_FILE), "medium"));
        assertNull(TagEffort.recordedEffort(runsDir.resolve(HEAD_FILE), null));
        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, "medium", "medium"));
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, "high", "medium"));
    }

    /** A harness answer has no replay block: its effort cannot be established, so even the catalog's is refused. */
    @Test
    void refusesAFileWithoutApiReplayProvenance() throws IOException {
        Files.writeString(runsDir.resolve(HEAD_FILE), "{\"summary\": \"TEST\", \"findings\": []}\n");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> TagEffort.refuseMixed(runsDir, "medium", "medium"));

        assertTrue(refused.getMessage().contains(HEAD_FILE), refused.getMessage());
        assertTrue(refused.getMessage().contains("not an API replay"), refused.getMessage());
        assertTrue(refused.getMessage().contains("REVIEW_EVAL_TAG"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, null, null));
    }

    /** A replay block that does not say it is an API replay is of unknown origin. */
    @Test
    void refusesAReplayBlockWithoutTheApiPath() throws IOException {
        write(HEAD_FILE, "{\"reasoningEffort\": \"medium\"}");

        assertThrows(IllegalArgumentException.class, () -> TagEffort.refuseMixed(runsDir, "medium", "medium"));
    }

    @Test
    void readsOnlyHeadFilesAndAcceptsANewTag() throws IOException {
        write("1-0123456-1.matches.json", "{\"reasoningEffort\": \"low\"}");

        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir, "high", "medium"));
        assertDoesNotThrow(() -> TagEffort.refuseMixed(runsDir.resolve("TEST-new-tag"), "high", "medium"));
    }
}
