package dev.codespire.orchestrator.prompt;

import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.scm.RepoRef;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class WorkerPromptTemplatesTest {

    @Inject
    WorkerPromptTemplates templates;

    @Inject
    PromptRegistry registry;

    @Test
    void packsTheRepoOverrideWhenOneExists() {
        // Both scopes customized, with conflicting content: proves the repo row wins rather than
        // merely being the only thing found (a global-first resolver would return "Global persona").
        registry.save(PromptKind.REVIEW, PromptScope.GLOBAL, "Global persona", "Diff:\n{{diff}}");
        registry.save(PromptKind.REVIEW, "acme/widgets", "Repo persona", "Diff:\n{{diff}}");

        assertEquals("Repo persona",
                templates.forKind(PromptKind.REVIEW, new RepoRef("acme", "widgets")).system());

        registry.reset(PromptKind.REVIEW);
        registry.reset(PromptKind.REVIEW, "acme/widgets");
    }

    @Test
    void fallsBackToGlobalForARepoWithNoOverride() {
        registry.reset(PromptKind.REVIEW);
        registry.save(PromptKind.REVIEW, PromptScope.GLOBAL, "Global persona", "Diff:\n{{diff}}");

        assertEquals("Global persona",
                templates.forKind(PromptKind.REVIEW, new RepoRef("acme", "other")).system());

        registry.reset(PromptKind.REVIEW);
    }

    @Test
    void packsNothingWhenNeitherScopeIsCustomized() {
        registry.reset(PromptKind.REVIEW);
        registry.reset(PromptKind.REVIEW, "acme/widgets");

        // null keeps the common case off the command entirely: the worker uses the built-in default.
        assertNull(templates.forKind(PromptKind.REVIEW, new RepoRef("acme", "widgets")));
    }

    /** Increment 2b's check: an addition saved for one repository reaches it, and not another. */
    @Test
    void lensAdditionsAreScopedToTheRepository() {
        registry.save(PromptKind.LENS_RULES, "acme/widgets", "- TEST-widgets-rule", "");
        try {
            assertEquals(new LensAdditions("", "", "- TEST-widgets-rule", ""),
                    templates.lensAdditions(new RepoRef("acme", "widgets")));
            assertEquals(LensAdditions.NONE, templates.lensAdditions(new RepoRef("acme", "gadgets")));
        } finally {
            registry.reset(PromptKind.LENS_RULES, "acme/widgets");
        }
    }

    /** No additions anywhere keep the command as it was: null, so an older worker sees nothing new. */
    @Test
    void aReviewCommandCarriesAdditionsOnlyWhenThereAreSome() {
        assertNull(templates.forReviewCommand(new RepoRef("acme", "plain")).lensAdditions());

        registry.save(PromptKind.LENS_CORRECTNESS, "acme/widgets", "- TEST-command-check", "");
        try {
            assertEquals("- TEST-command-check",
                    templates.forReviewCommand(new RepoRef("acme", "widgets")).lensAdditions().correctness());
        } finally {
            registry.reset(PromptKind.LENS_CORRECTNESS, "acme/widgets");
        }
    }

    @Test
    void aGlobalAdditionReachesEveryRepository() {
        registry.save(PromptKind.LENS_SECURITY, PromptScope.GLOBAL, "- TEST-global-check", "");
        try {
            assertEquals("- TEST-global-check", templates.lensAdditions(new RepoRef("acme", "gadgets")).security());
        } finally {
            registry.reset(PromptKind.LENS_SECURITY);
        }
    }

    @Test
    void aBlankRepositoryRowOverridesTheGlobalAddition() {
        registry.save(PromptKind.LENS_TESTS, PromptScope.GLOBAL, "- TEST-global-test-check", "");
        registry.save(PromptKind.LENS_TESTS, "acme/widgets", "", "");
        try {
            assertEquals("", templates.lensAdditions(new RepoRef("acme", "widgets")).tests());
            assertEquals("- TEST-global-test-check",
                    templates.lensAdditions(new RepoRef("acme", "gadgets")).tests());
        } finally {
            registry.reset(PromptKind.LENS_TESTS);
            registry.reset(PromptKind.LENS_TESTS, "acme/widgets");
        }
    }
}
