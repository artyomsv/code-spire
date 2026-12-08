package dev.codespire.revieweval;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.llmcatalog.CatalogApiDialect;
import dev.codespire.llmcatalog.CatalogModel;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The reasoning effort the replay sends: the catalog entry's, or the workflow input's in its place. */
class ReplayCredentialTest {

    /** The settings of a run on {@code providerType} with {@code effort} in place of the catalog's, or null. */
    static EvalOptions options(String providerType, String effort) {
        return new EvalOptions("TEST-tag", ReviewDepth.STANDARD, true, effort,
                new EvalOptions.Endpoint(providerType, "https://TEST.invalid/v1", "TEST-model"), 100_000L, Set.of(),
                new EvalOptions.Paths(Path.of("TEST-set"), Path.of("TEST-prs"), null));
    }

    private static CatalogModel entry(CatalogApiDialect api) {
        return new CatalogModel("TEST-model", "openai", "TEST model", List.of(), null, 1_000_000L, null, null, api,
                null);
    }

    private static CatalogApiDialect dialect(String reasoningEffort) {
        return new CatalogApiDialect(CatalogApiDialect.OutputTokenParam.MAX_COMPLETION_TOKENS, true, reasoningEffort);
    }

    @Test
    void anOverrideReplacesTheCatalogsEffortAndKeepsTheRestOfItsDialect() {
        LlmCredential credential = ReplayCredential.of(options("openai", "high"), entry(dialect(null)), "TEST-key");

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
    void theEffortSentIsTheOverrideOrTheCatalogsOnTheOpenAiCompatibleType() {
        CatalogModel entry = entry(dialect("medium"));

        assertEquals("high", ReplayCredential.sentEffort(options("openai", "high"), entry));
        assertEquals("medium", ReplayCredential.sentEffort(options("openai", null), entry));
        assertEquals("medium", ReplayCredential.catalogEffort(options("openai", "high"), entry));
    }

    /** nativeParameters leaves the effort out, so a native run records none sent, though the catalog names one. */
    @Test
    void aNativeProviderTypeSendsNoEffortEvenWhenTheCatalogNamesOne() {
        CatalogModel entry = entry(dialect("medium"));

        assertNull(ReplayCredential.sentEffort(options("anthropic", null), entry));
        assertNull(ReplayCredential.sentEffort(options("gemini", null), entry));
        assertNull(ReplayCredential.catalogEffort(options("anthropic", null), entry));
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
