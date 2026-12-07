package dev.codespire.contract.command;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A command from an orchestrator that predates the agent settings must read as four agents in Economy: an {@code int}
 * defaulting to 0 would silently drop every repository agent (review agents increment 2, Review Focus 1).
 */
class ActionCommandAgentsTest {

    private static final RepoRef REPO = new RepoRef("TEST-work", "app");

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void anAbsentAgentsFieldIsTheDefault() throws Exception {
        GenerateReview generate = new GenerateReview("TEST-r-1", REPO, 5L, "sha", "ctx", 1, null, null, null, null,
                null, null, null).withAgents(new ReviewAgents(3, ReviewDepth.THOROUGH, 9));
        ObjectNode generateJson = (ObjectNode) mapper.readTree(mapper.writeValueAsString(generate));
        generateJson.remove("agents");
        PrepareHarnessReview prepare = new PrepareHarnessReview("TEST-r-1", REPO, 5L, "sha", "ctx", null, null, 1,
                ReviewRunBinding.Kind.REVIEW).withMaxRepoAgents(9);
        ObjectNode prepareJson = (ObjectNode) mapper.readTree(mapper.writeValueAsString(prepare));
        prepareJson.remove("maxRepoAgents");

        GenerateReview generateBack = (GenerateReview) mapper.treeToValue(generateJson, ActionCommand.class);
        PrepareHarnessReview prepareBack = (PrepareHarnessReview) mapper.treeToValue(prepareJson, ActionCommand.class);

        assertEquals(ReviewAgents.DEFAULT, generateBack.agents());
        assertEquals(4, generateBack.agents().maxRepoAgents());
        assertEquals(4, prepareBack.maxRepoAgentsOrDefault());
    }

    /** Review of PR #502, H-3: an orchestrator from before separate runs sends no capability, which reads as none. */
    @Test
    void anAbsentSeparateRunsCapabilityIsOff() throws Exception {
        GenerateReview generate = new GenerateReview("TEST-r-1", REPO, 5L, "sha", "ctx", 1, null, null, null, null,
                null, null, null).withAgents(new ReviewAgents(3, ReviewDepth.THOROUGH, 9).withSeparateRuns());
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(generate));
        ((ObjectNode) json.get("agents")).remove("separateRuns");

        GenerateReview back = (GenerateReview) mapper.treeToValue(json, ActionCommand.class);

        assertEquals(new ReviewAgents(3, ReviewDepth.THOROUGH, 9), back.agents());
    }

    @Test
    void theAgentsRoundTrip() throws Exception {
        ReviewAgents agents = new ReviewAgents(2, ReviewDepth.STANDARD, 0);
        GenerateReview generate = new GenerateReview("TEST-r-1", REPO, 5L, "sha", "ctx", 1, null, null, null, null,
                null, null, null).withAgents(agents);
        PrepareHarnessReview prepare = new PrepareHarnessReview("TEST-r-1", REPO, 5L, "sha", "ctx", null, null, 1,
                ReviewRunBinding.Kind.REVIEW).withMaxRepoAgents(0);

        GenerateReview generateBack = (GenerateReview) mapper.readValue(mapper.writeValueAsString(generate),
                ActionCommand.class);
        PrepareHarnessReview prepareBack = (PrepareHarnessReview) mapper.readValue(mapper.writeValueAsString(prepare),
                ActionCommand.class);

        assertEquals(agents, generateBack.agents());
        assertEquals(0, prepareBack.maxRepoAgentsOrDefault());
    }

    /** Review agents, increment 3: an orchestrator before separate harness runs sends no agents, so none fan out. */
    @Test
    void aPrepareWithoutAgentsHasNoFanOut() throws Exception {
        PrepareHarnessReview prepare = new PrepareHarnessReview("TEST-r-1", REPO, 5L, "sha", "ctx", null, null, 1,
                ReviewRunBinding.Kind.REVIEW).withMaxRepoAgents(3);

        PrepareHarnessReview back = (PrepareHarnessReview) mapper.readValue(mapper.writeValueAsString(prepare),
                ActionCommand.class);

        assertNull(back.agents());
        assertEquals(3, back.maxRepoAgentsOrDefault());
    }

    @Test
    void theCapReadsAgentsFirst() {
        PrepareHarnessReview prepare = new PrepareHarnessReview("TEST-r-1", REPO, 5L, "sha", "ctx", null, null, 1,
                ReviewRunBinding.Kind.REVIEW).withMaxRepoAgents(4)
                .withAgents(new ReviewAgents(1, ReviewDepth.THOROUGH, 2).withSeparateRuns());

        assertEquals(2, prepare.maxRepoAgentsOrDefault());
    }

    @Test
    void withLensAdditionsKeepsAgents() {
        ReviewAgents agents = new ReviewAgents(2, ReviewDepth.STANDARD, 7);
        GenerateReview generate = new GenerateReview("TEST-r-1", REPO, 5L, "sha", "ctx", 1, null, null, null, null,
                null, null, null).withAgents(agents);

        assertEquals(agents, generate.withLensAdditions(new LensAdditions("- TEST-s", "", "", "")).agents());
    }
}
