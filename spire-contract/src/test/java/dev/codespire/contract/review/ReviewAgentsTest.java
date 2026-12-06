package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReviewAgentsTest {

    @Test
    void refusesAnOutOfRangeCap() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewAgents(1, ReviewDepth.ECONOMY, -1));
        assertThrows(IllegalArgumentException.class, () -> new ReviewAgents(1, ReviewDepth.ECONOMY, 17));

        assertEquals(0, new ReviewAgents(1, ReviewDepth.ECONOMY, 0).maxRepoAgents());
        assertEquals(16, new ReviewAgents(1, ReviewDepth.ECONOMY, 16).maxRepoAgents());
    }

    @Test
    void nullDepthIsEconomy() {
        assertEquals(ReviewDepth.ECONOMY, new ReviewAgents(2, null, 4).depth());
    }

    @Test
    void refusesARunBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewAgents(0, ReviewDepth.ECONOMY, 4));
    }

    @Test
    void theDefaultIsFourAgentsInEconomyOnRunOne() {
        assertEquals(new ReviewAgents(1, ReviewDepth.ECONOMY, 4), ReviewAgents.DEFAULT);
    }

    /** Review of PR #502, H-3: only an orchestrator that can hold a fan-out says so; nothing else fans out. */
    @Test
    void separateRunsAreOffUnlessTheOrchestratorSaysSo() {
        ReviewAgents old = new ReviewAgents(2, ReviewDepth.THOROUGH, 9);

        assertFalse(old.separateRuns());
        assertFalse(ReviewAgents.DEFAULT.separateRuns());
        assertEquals(new ReviewAgents(2, ReviewDepth.THOROUGH, 9, true), old.withSeparateRuns());
    }
}
