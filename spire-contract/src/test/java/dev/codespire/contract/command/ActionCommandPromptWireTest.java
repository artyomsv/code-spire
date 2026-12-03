package dev.codespire.contract.command;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ActionCommandPromptWireTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void generateReviewRoundTripsPromptTemplates() throws Exception {
        PromptTemplate review = new PromptTemplate(PromptKind.REVIEW, "sys", "body {{diff}}");
        GenerateReview cmd = new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha",
                "ctx", 1, null, null, null, null, review, null);
        String json = mapper.writeValueAsString(cmd);
        GenerateReview back = (GenerateReview) mapper.readValue(json, ActionCommand.class);
        assertEquals("body {{diff}}", back.reviewPrompt().body());
        assertNull(back.reconcilePrompt());
    }

    @Test
    void legacyConstructorLeavesPromptsNull() {
        GenerateReview cmd = new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha",
                "ctx", 1, null, null, null);
        assertNull(cmd.reviewPrompt());
        assertNull(cmd.reconcilePrompt());
        assertNull(cmd.lensAdditions());
    }

    @Test
    void lensAdditionsRoundTrip() throws Exception {
        GenerateReview cmd = new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha", "ctx", 1, null, null,
                null, null, null, null, new LensAdditions("- TEST-s", "", "- TEST-r", null));
        GenerateReview back = (GenerateReview) mapper.readValue(mapper.writeValueAsString(cmd), ActionCommand.class);
        assertEquals(new LensAdditions("- TEST-s", "", "- TEST-r", ""), back.lensAdditions());
    }

    /** A command from an orchestrator older than increment 2b has no lensAdditions member: none, not a failure. */
    @Test
    void anOldCommandWithoutLensAdditionsReadsAsNone() throws Exception {
        GenerateReview cmd = new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha", "ctx", 1, null, null,
                null, null, null, null, LensAdditions.NONE);
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(cmd));
        json.remove("lensAdditions");
        GenerateReview back = (GenerateReview) mapper.treeToValue(json, ActionCommand.class);
        assertNull(back.lensAdditions());
        assertEquals("r-1", back.reviewId());
    }

    @Test
    void withLensAdditionsKeepsEveryOtherComponent() {
        PromptTemplate review = new PromptTemplate(PromptKind.REVIEW, "TEST-sys", "{{diff}}");
        PromptTemplate reconcile = new PromptTemplate(PromptKind.RECONCILE, "TEST-rec", "{{prior_findings}} {{diff}}");
        GenerateReview cmd = new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha", "ctx", 2, "TEST-prov",
                "TEST-scm", "TEST-llm", null, review, reconcile, null);
        LensAdditions additions = new LensAdditions("", "- TEST-c", "", "");

        assertEquals(new GenerateReview("r-1", new RepoRef("ws", "slug"), 5L, "sha", "ctx", 2, "TEST-prov",
                "TEST-scm", "TEST-llm", null, review, reconcile, additions), cmd.withLensAdditions(additions));
    }
}
