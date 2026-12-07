package dev.codespire.revieweval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpendCapTest {

    @Test
    void admitsCallsWhoseEstimateFitsUnderTheCap() {
        SpendCap cap = new SpendCap(1_000);
        cap.record(400L);

        assertDoesNotThrow(() -> cap.admit(600));
        assertEquals(400, cap.spentMillicents());
    }

    @Test
    void refusesTheNextCallsWhenTheirEstimateWouldPassTheCap() {
        SpendCap cap = new SpendCap(1_000);
        cap.record(400L);

        SpendCap.Reached reached = assertThrows(SpendCap.Reached.class, () -> cap.admit(601));

        assertTrue(reached.getMessage().contains("cap"), reached.getMessage());
    }

    @Test
    void refusesEveryLaterCallOnceACostIsUnknown() {
        SpendCap cap = new SpendCap(1_000_000);
        cap.record(null);

        assertTrue(cap.costUnknown());
        assertThrows(SpendCap.Reached.class, () -> cap.admit(1));
    }

    @Test
    void countsWhatEachCallCost() {
        SpendCap cap = new SpendCap(1_000);
        cap.record(250L);
        cap.record(250L);

        assertEquals(500, cap.spentMillicents());
        assertThrows(SpendCap.Reached.class, () -> cap.admit(501));
    }

    @Test
    void refusesACapOfZero() {
        assertThrows(IllegalArgumentException.class, () -> new SpendCap(0));
    }
}
