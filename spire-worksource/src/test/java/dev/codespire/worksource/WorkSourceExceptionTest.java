package dev.codespire.worksource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A failure says two things apart: whether the tracker refused the account, and whether a write is ruled out. */
class WorkSourceExceptionTest {

    private static WorkSourceException beforeWrite(RuntimeException failure) {
        return assertThrows(WorkSourceException.class, () -> WorkSourceException.beforeWrite(() -> { throw failure; }));
    }

    /** The stored title of a ticket is hidden by this mark, also when a comment found the refusal. */
    @Test
    void aRefusalBeforeAWriteIsStillARefusal() {
        WorkSourceException refused = beforeWrite(new WorkSourceException("TEST-refused", true));
        assertTrue(refused.accessLost());
        assertTrue(refused.nothingWritten());
    }

    @Test
    void anyOtherFailureBeforeAWriteIsNoRefusal() {
        assertFalse(beforeWrite(new WorkSourceException("TEST-outage")).accessLost());
        assertFalse(beforeWrite(new IllegalStateException("TEST-outage")).accessLost());
    }

    @Test
    void aRefusalAloneDoesNotRuleAWriteOut() {
        assertFalse(new WorkSourceException("TEST-refused", true).nothingWritten());
    }

    /** The caller stopped waiting during the reads: no write was sent, and the tracker refused nothing. */
    @Test
    void anEndedWaitIsNoRefusal() throws Exception {
        WriteBoundary boundary = new WriteBoundary();
        WorkSourceException ended = boundary.call(() -> {
            WriteBoundary.reading();
            return boundary.stopWaiting();
        });
        assertTrue(ended.nothingWritten());
        assertFalse(ended.accessLost());
    }
}
