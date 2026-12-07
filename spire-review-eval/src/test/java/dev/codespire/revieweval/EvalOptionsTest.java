package dev.codespire.revieweval;

import dev.codespire.contract.review.ReviewDepth;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalOptionsTest {

    private static Map<String, String> env() {
        Map<String, String> env = new HashMap<>();
        env.put("REVIEW_EVAL_TAG", "TEST-api-standard");
        env.put("REVIEW_EVAL_DEPTH", "Standard");
        env.put("REVIEW_EVAL_PROVIDER_TYPE", "OpenAI");
        env.put("REVIEW_EVAL_BASE_URL", "https://TEST.invalid/v1");
        env.put("REVIEW_EVAL_MODEL", "TEST-model");
        env.put("REVIEW_EVAL_PR_DIR", "TEST-prs");
        return env;
    }

    @Test
    void readsTheWorkflowInputsWithTheirDefaults() {
        EvalOptions options = EvalOptions.from(env());

        assertEquals(ReviewDepth.STANDARD, options.depth());
        assertEquals("openai", options.endpoint().type());
        assertTrue(options.verify(), "the 7c verify call runs unless switched off");
        assertEquals(4_000_000L, options.capMillicents(), "$40.00 by default");
        assertTrue(options.prs().isEmpty());
        assertNull(options.paths().agentsDir());
    }

    @Test
    void readsTheSpendCapInDollarsAndCents() {
        assertEquals(1_250_000L, EvalOptions.capMillicents("12.50"));
        assertEquals(100_000L, EvalOptions.capMillicents(" 1 "));
    }

    @Test
    void refusesACapThatIsZeroTooLargeOrFinerThanACent() {
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.capMillicents("0"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.capMillicents("4000"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.capMillicents("1.234"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.capMillicents("forty"));
    }

    @Test
    void readsAPullRequestListWithSpacesOrCommas() {
        assertEquals(Set.of(456L, 457L, 458L), EvalOptions.prs("456, 457 458"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.prs("456 #457"));
    }

    @Test
    void refusesATagThatIsAPath() {
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.tag("../baseline"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.tag(".hidden"));
    }

    @Test
    void namesTheMissingVariable() {
        Map<String, String> env = env();
        env.remove("REVIEW_EVAL_MODEL");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> EvalOptions.from(env));

        assertTrue(refused.getMessage().contains("REVIEW_EVAL_MODEL"), refused.getMessage());
    }

    @Test
    void readsVerifyAsTrueOrFalseOnly() {
        assertFalse(EvalOptions.flag("false"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.flag("no"));
    }
}
