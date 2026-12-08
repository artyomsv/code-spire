package dev.codespire.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one answer to "does this provider type send a reasoning effort", which the API replay asks too. */
class LangChain4jLlmProviderReasoningEffortTest {

    @Test
    void onlyTheOpenAiCompatibleTypeSendsAReasoningEffort() {
        assertTrue(LangChain4jLlmProvider.sendsReasoningEffort("openai"));
        assertFalse(LangChain4jLlmProvider.sendsReasoningEffort("anthropic"), "nativeParameters leaves it out");
        assertFalse(LangChain4jLlmProvider.sendsReasoningEffort("gemini"), "nativeParameters leaves it out");
    }
}
