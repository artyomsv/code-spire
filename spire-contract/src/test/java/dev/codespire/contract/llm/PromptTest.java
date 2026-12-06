package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PromptTest {

    @Test
    void twoArgHasNoTail() {
        Prompt prompt = new Prompt("TEST-system", "TEST-user");

        assertNull(prompt.tail());
        assertEquals(new Prompt("TEST-system", "TEST-user", null), prompt);
    }
}
