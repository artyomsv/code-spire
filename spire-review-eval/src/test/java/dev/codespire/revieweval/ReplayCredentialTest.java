package dev.codespire.revieweval;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.llmcatalog.CatalogApiDialect;
import dev.codespire.llmcatalog.CatalogModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The reasoning effort the replay sends: the catalog entry's, or the workflow input's in its place. */
class ReplayCredentialTest {

    private static final EvalOptions.Endpoint ENDPOINT = new EvalOptions.Endpoint("openai", "https://TEST.invalid/v1",
            "TEST-model");

    private static CatalogModel entry(CatalogApiDialect api) {
        return new CatalogModel("TEST-model", "openai", "TEST model", List.of(), null, 1_000_000L, null, null, api,
                null);
    }

    private static CatalogApiDialect dialect(String reasoningEffort) {
        return new CatalogApiDialect(CatalogApiDialect.OutputTokenParam.MAX_COMPLETION_TOKENS, true, reasoningEffort);
    }

    @Test
    void anOverrideReplacesTheCatalogsEffortAndKeepsTheRestOfItsDialect() {
        LlmCredential credential = ReplayCredential.of(ENDPOINT, entry(dialect(null)), "TEST-key", "high");

        ModelParamProfile profile = credential.profile();
        assertEquals("high", profile.reasoningEffort());
        assertEquals(ModelParamProfile.OutputTokenParam.MAX_COMPLETION_TOKENS, profile.outputTokenParam());
        assertTrue(profile.supportsTemperature());
    }

    @Test
    void anOverrideReplacesAnEffortTheCatalogNames() {
        assertEquals("low", ReplayCredential.profile(dialect("medium"), "low").reasoningEffort());
    }

    @Test
    void noOverrideKeepsTheCatalogsEffort() {
        assertEquals("medium", ReplayCredential.profile(dialect("medium"), null).reasoningEffort());
        assertNull(ReplayCredential.profile(dialect(null), null).reasoningEffort(), "a null effort is not sent");
        assertEquals(ReplayCredential.profile(dialect("medium")), ReplayCredential.profile(dialect("medium"), null));
    }

    @Test
    void anOverrideAppliesOnTheClassicDialectToo() {
        ModelParamProfile profile = ReplayCredential.profile(null, "high");

        assertEquals("high", profile.reasoningEffort());
        assertEquals(ModelParamProfile.OutputTokenParam.MAX_TOKENS, profile.outputTokenParam());
    }

    @Test
    void acceptsExactlyTheEffortsTheCatalogValidatorAllows() {
        for (String effort : EvalOptions.REASONING_EFFORTS) {
            assertEquals(effort, EvalOptions.reasoningEffort(effort));
        }
        assertEquals(3, EvalOptions.REASONING_EFFORTS.size());
    }
}
