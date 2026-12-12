package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.ForgeBodyLimit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The model summary's cap (artyomsv/code-spire#529, review of PR artyomsv/code-spire#542). */
class ModelSummaryTest {

    @Test
    void aShortSummaryIsKeptAndNoneIsEmpty() {
        String summary = "TEST a short summary";
        assertSame(summary, ModelSummary.capped(summary));
        assertEquals("", ModelSummary.capped(null));
    }

    @Test
    void aLongSummaryIsCutAtTheCapAndSaysSoWithoutBlamingTheForge() {
        String capped = ModelSummary.capped("TEST a long summary line\n".repeat(5_000));
        assertTrue(ForgeBodyLimit.bytes(capped) <= ModelSummary.CAP_BYTES, "bytes " + ForgeBodyLimit.bytes(capped));
        assertTrue(capped.contains("this summary was cut at " + ModelSummary.CAP_BYTES + " bytes"), capped);
        assertFalse(capped.contains("forge"));
    }
}
