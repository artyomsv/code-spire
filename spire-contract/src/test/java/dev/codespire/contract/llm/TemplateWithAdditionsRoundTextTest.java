package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The round text ends both system messages and survives every wither (round-aware re-review, slice 2). */
class TemplateWithAdditionsRoundTextTest {

    private static final TemplateWithAdditions REVIEW =
            TemplateWithAdditions.of(PromptCatalog.defaultTemplate(PromptKind.REVIEW));

    @Test
    void noRoundTextIsTodaysMessageByteForByte() {
        assertEquals(REVIEW.system(), REVIEW.withRoundText("").system());
        assertEquals(REVIEW.agentSystem(), REVIEW.withRoundText(null).agentSystem());
    }

    @Test
    void theRoundTextEndsBothSystemMessages() {
        TemplateWithAdditions round = REVIEW.withRoundText("ROUND");
        assertEquals(REVIEW.system() + "\n\nROUND", round.system());
        assertEquals(REVIEW.agentSystem() + "\n\nROUND", round.agentSystem());
    }

    @Test
    void theOtherWithersKeepTheRoundText() {
        TemplateWithAdditions round = REVIEW.withRoundText("ROUND");
        assertEquals("ROUND", round.withAgents(List.of()).roundText());
        assertEquals("ROUND", round.withLenses(Set.of()).roundText());
        assertTrue(round.withLenses(Set.of()).system().endsWith("\n\nROUND"));
    }
}
