package dev.codespire.secrets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

class WithoutTextTest {

    private static final String SECRET = "TEST-SECRET-NOT-REAL";

    @Test
    void theClassAndTheStackStayAndNoTextDoes() {
        IllegalStateException failure = new IllegalStateException("read " + SECRET, new IllegalArgumentException(SECRET));
        failure.addSuppressed(new RuntimeException(SECRET));

        WithoutText shown = WithoutText.of(failure);

        StringWriter printed = new StringWriter();
        shown.printStackTrace(new PrintWriter(printed, true));
        assertFalse(printed.toString().contains(SECRET), printed::toString);
        assertTrue(printed.toString().contains("java.lang.IllegalStateException, caused by java.lang.IllegalArgumentException"));
        assertArrayEquals(failure.getStackTrace(), shown.getStackTrace());
        assertEquals(0, shown.getSuppressed().length);
    }

    @Test
    void aCircleOfCausesEnds() {
        RuntimeException first = new RuntimeException(SECRET);
        first.initCause(new RuntimeException(SECRET, first));

        assertFalse(WithoutText.of(first).getMessage().contains(SECRET));
    }
}
