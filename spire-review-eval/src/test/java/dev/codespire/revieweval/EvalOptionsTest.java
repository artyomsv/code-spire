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
        assertNull(options.reasoningEffort(), "the catalog's reasoning effort unless the input names one");
    }

    @Test
    void readsAReasoningEffortThatReplacesTheCatalogs() {
        Map<String, String> env = env();
        env.put("REVIEW_EVAL_REASONING_EFFORT", "High");

        assertEquals("high", EvalOptions.from(env).reasoningEffort());
        assertEquals("low", EvalOptions.reasoningEffort(" low "));
        assertEquals("medium", EvalOptions.reasoningEffort("medium"));
    }

    @Test
    void readsCatalogOrBlankAsTheCatalogsReasoningEffort() {
        assertNull(EvalOptions.reasoningEffort("catalog"));
        assertNull(EvalOptions.reasoningEffort(""));
        assertNull(EvalOptions.reasoningEffort("  "));
    }

    @Test
    void refusesAnUnknownReasoningEffortBeforeAnythingIsSpent() {
        Map<String, String> env = env();
        env.put("REVIEW_EVAL_REASONING_EFFORT", "xhigh");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> EvalOptions.from(env));

        assertTrue(refused.getMessage().contains("REVIEW_EVAL_REASONING_EFFORT"), refused.getMessage());
        assertTrue(refused.getMessage().contains("xhigh"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.reasoningEffort("none"));
    }

    /**
     * The native Anthropic and Gemini clients leave the reasoning effort out, so an override there would pay for the
     * provider's default while the files said otherwise. Refused by {@code run} before the catalog, the key or any
     * call is read: the reading of the settings is its first step.
     */
    @Test
    void refusesAnOverrideForAProviderTypeThatSendsNoReasoningEffortBeforeAnythingIsSpent() {
        for (String type : new String[] {"anthropic", "gemini"}) {
            Map<String, String> env = env();
            env.put("REVIEW_EVAL_PROVIDER_TYPE", type);
            env.put("REVIEW_EVAL_REASONING_EFFORT", "high");

            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> ReviewEvalMain.run(env));

            assertTrue(refused.getMessage().contains("REVIEW_EVAL_REASONING_EFFORT"), refused.getMessage());
            assertTrue(refused.getMessage().contains(type), refused.getMessage());
            env.put("REVIEW_EVAL_REASONING_EFFORT", "catalog");
            assertNull(EvalOptions.from(env).reasoningEffort(), "the catalog setting stays allowed on " + type);
        }
    }

    @Test
    void theSummaryLineNamesTheReasoningEffortSettingAndTheOneSent() {
        Map<String, String> env = env();
        env.put("REVIEW_EVAL_REASONING_EFFORT", "high");

        String overridden = ReviewEvalMain.settingsLine(EvalOptions.from(env), "high");
        String catalog = ReviewEvalMain.settingsLine(EvalOptions.from(env()), null);

        assertTrue(overridden.contains("reasoning effort high"), overridden);
        assertTrue(overridden.endsWith("reasoning effort sent: high"), overridden);
        assertTrue(catalog.contains("reasoning effort catalog"), catalog);
        assertTrue(catalog.endsWith("reasoning effort sent: none"), catalog);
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
    void acceptsAnHttpsBaseUrlAndPlainHttpOnlyOnTheLocalHost() {
        assertEquals("https://TEST.invalid/v1", EvalOptions.baseUrl("https://TEST.invalid/v1"));
        assertEquals("http://localhost:8080/v1", EvalOptions.baseUrl("http://localhost:8080/v1"));
        assertEquals("http://127.0.0.1:8080", EvalOptions.baseUrl("http://127.0.0.1:8080"));
    }

    @Test
    void refusesABaseUrlTheKeyMustNotBeSentTo() {
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("http://TEST.invalid/v1"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("https://user:pw@TEST.invalid/v1"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("https://TEST.invalid/v1?key=x"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("https://TEST.invalid/v1#x"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("ftp://TEST.invalid/"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("https:///v1"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.baseUrl("not a url"));
    }

    @Test
    void refusesAPlainHttpBaseUrlBeforeAnythingIsBuilt() {
        Map<String, String> env = env();
        env.put("REVIEW_EVAL_BASE_URL", "http://TEST.invalid/v1");

        assertThrows(IllegalArgumentException.class, () -> EvalOptions.from(env));
    }

    @Test
    void readsVerifyAsTrueOrFalseOnly() {
        assertFalse(EvalOptions.flag("false"));
        assertThrows(IllegalArgumentException.class, () -> EvalOptions.flag("no"));
    }
}
