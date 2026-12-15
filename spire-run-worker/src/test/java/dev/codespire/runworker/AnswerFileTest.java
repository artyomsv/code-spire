package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Only a write of the answer file is a delivery attempt; naming it is not (measured 2026-12-15: a {@code printenv
 * SPIRE_ARTIFACT} blocked the fallback and lost a reply). Inputs are the tool call's input as the fold receives it, a
 * JSON object whose quotes inside strings are escaped.
 */
class AnswerFileTest {

    private static boolean shell(String command) {
        return AnswerFile.writtenBy("Bash", "{\"command\":\"" + command + "\"}");
    }

    @Test
    void readingOrNamingTheFileIsNoWrite() {
        assertFalse(shell("cat /inputs/thread.md; printenv SPIRE_ARTIFACT"), "the measured Q6 call");
        assertFalse(shell("echo $SPIRE_ARTIFACT"));
        assertFalse(shell("ls -l \\\"$SPIRE_ARTIFACT\\\"; cat \\\"${SPIRE_ARTIFACT}\\\""));
        assertFalse(shell("printenv SPIRE_ARTIFACT > /dev/null 2>&1"));
    }

    @Test
    void theReplyPromptsHeredocIsAWrite() {
        assertTrue(shell("cat <<'SPIRE_REPLY' | cat\\nTEST-reply\\nSPIRE_REPLY"), "the delimiter alone counts");
    }

    @Test
    void aRedirectIntoTheFileIsAWrite() {
        assertTrue(shell("cat > \\\"$SPIRE_ARTIFACT\\\" < /tmp/TEST-reply"));
        assertTrue(shell("echo hi >> ${SPIRE_ARTIFACT}"));
        assertTrue(shell("echo hi >/scratch/artifact.md"));
        assertTrue(shell("echo hi >| \\\"$SPIRE_ARTIFACT\\\""), "the noclobber override");
    }

    @Test
    void teeIntoTheFileIsAWrite() {
        assertTrue(shell("echo TEST-reply | tee \\\"$SPIRE_ARTIFACT\\\""));
        assertTrue(shell("echo TEST-reply | tee -a ${SPIRE_ARTIFACT}"));
    }

    @Test
    void aFileWritingToolOnTheFileIsAWrite() {
        assertTrue(AnswerFile.writtenBy("Write", "{\"file_path\":\"/scratch/artifact.md\",\"content\":\"TEST-reply\"}"));
        assertTrue(AnswerFile.writtenBy("Edit", "{\"file_path\":\"$SPIRE_ARTIFACT\",\"old_string\":\"\"}"));
        assertTrue(AnswerFile.writtenBy("MultiEdit", "{\"file_path\":\"/scratch/artifact.md\",\"edits\":[]}"));
        assertTrue(AnswerFile.writtenBy("NotebookEdit", "{\"notebook_path\":\"/scratch/artifact.md\"}"));
        assertFalse(AnswerFile.writtenBy("Write", "{\"file_path\":\"/scratch/TEST-notes.md\",\"content\":\"x\"}"));
        assertFalse(AnswerFile.writtenBy("Read", "{\"file_path\":\"/scratch/artifact.md\"}"), "reading is no write");
    }
}
