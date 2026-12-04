package dev.codespire.orchestrator.review.run;

import dev.codespire.orchestrator.readmodel.ReviewProjection.DiffSize;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A harness review run's wall clock scales with its diff (review quality increment 6c). */
class ReviewWallClockTest {

    private static final long BASE = 900;
    private static final long MAX = 1800;

    @Test
    void anUnknownSizeGetsTheBase() {
        assertEquals(BASE, ReviewWallClock.seconds(null, BASE, MAX));
    }

    @Test
    void eachKibAddsThreeSeconds() {
        assertEquals(BASE, ReviewWallClock.seconds(new DiffSize(0, false), BASE, MAX));
        assertEquals(BASE + 3, ReviewWallClock.seconds(new DiffSize(1, false), BASE, MAX), "a part KiB counts whole");
        assertEquals(BASE + 300, ReviewWallClock.seconds(new DiffSize(100 * 1024, false), BASE, MAX));
    }

    @Test
    void aLargeDiffStopsAtTheCeiling() {
        assertEquals(MAX, ReviewWallClock.seconds(new DiffSize(300 * 1024, false), BASE, MAX));
        assertEquals(MAX, ReviewWallClock.seconds(new DiffSize(50L * 1024 * 1024, false), BASE, MAX));
    }

    /** A truncated diff measured only what was kept: it gets the ceiling, whatever its measured size. */
    @Test
    void aTruncatedDiffGetsTheCeiling() {
        assertEquals(MAX, ReviewWallClock.seconds(new DiffSize(10, true), BASE, MAX));
    }

    @Test
    void aNegativeSizeIsNoSize() {
        assertEquals(BASE, ReviewWallClock.seconds(new DiffSize(-5, false), BASE, MAX));
    }
}
