package dev.codespire.runworker;

import org.jboss.logging.Logger;
import org.jboss.logging.MDC;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A fielded warning leaves the MDC as it found it: a caller's run id survives, a field of its own does not stay. */
class FieldedLogTest {

    private static final Logger LOG = Logger.getLogger(FieldedLogTest.class);

    @AfterEach
    void clean() {
        MDC.remove(RunDispatcher.RUN_ID_MDC);
        MDC.remove(FieldedLog.EXCEPTION_CLASS);
    }

    @Test
    void theCallersFieldsArePutBackAndItsOwnAreRemoved() {
        MDC.put(RunDispatcher.RUN_ID_MDC, "TEST-run-caller");

        FieldedLog.warn(LOG, "TEST warning", Map.of(RunDispatcher.RUN_ID_MDC, "TEST-run-other",
                FieldedLog.EXCEPTION_CLASS, "TEST-exception"));

        assertEquals("TEST-run-caller", MDC.get(RunDispatcher.RUN_ID_MDC));
        assertNull(MDC.get(FieldedLog.EXCEPTION_CLASS));
    }

    @Test
    void anExceptionIsNamedByItsClassOnly() {
        Map<String, String> fields = FieldedLog.exception(new IllegalStateException("TEST-secret-message"));

        assertEquals(Map.of(FieldedLog.EXCEPTION_CLASS, "IllegalStateException"), fields);
    }
}
