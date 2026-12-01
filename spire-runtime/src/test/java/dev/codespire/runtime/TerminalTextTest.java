package dev.codespire.runtime;

import static dev.codespire.runtime.TerminalText.strip;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TerminalTextTest {

    @Test
    void colourAndCursorCodesAreRemoved() {
        assertEquals("TEST-CODE-1234", strip("\u001b[1;32mTEST-CODE-1234\u001b[0m"));
        assertEquals("open TEST-link", strip("\u001b[2Kopen \u001b[4mTEST-link\u001b[0m  "));
    }

    @Test
    void aPlainLineIsUnchanged() {
        assertEquals("TEST-plain line [1] 42", strip("TEST-plain line [1] 42"));
    }
}
