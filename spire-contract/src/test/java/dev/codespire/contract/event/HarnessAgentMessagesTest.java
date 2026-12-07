package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review agents, increment 3: the harness agent entry and the flags it brings. A message without them, from a sender
 * before increment 3, reads as today's single run on the API's shapes.
 */
class HarnessAgentMessagesTest {

    private static final String REVIEW_ID = "review::TEST-work/app#7";
    private static final RepoRef REPO = new RepoRef("TEST-work", "app");
    private static final String COMMIT = "a".repeat(40);
    private static final HarnessAgentEntry ENTRY = new HarnessAgentEntry("migrations", 2, List.of("db/**"));

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private PrepareHarnessReview prepare() {
        return new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, "TEST-context", "TEST-scm", null, 2,
                ReviewRunBinding.Kind.REVIEW);
    }

    private <T> T withoutField(Object message, String field, Class<T> root) throws Exception {
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(message));
        json.remove(field);
        return mapper.treeToValue(json, root);
    }

    @Test
    void anAbsentEntryIsTodaysSingleRun() throws Exception {
        PrepareHarnessReview prepare = prepare().withEntry(ENTRY);
        FinishHarnessReview finish = new FinishHarnessReview(REVIEW_ID, REPO, 7, COMMIT, 2,
                ReviewRunBinding.Kind.REVIEW, "{}", null, "TEST-scm").withEntry(ENTRY);
        HarnessReviewPrepared prepared = new HarnessReviewPrepared(REVIEW_ID, 7, COMMIT, 2,
                ReviewRunBinding.Kind.REVIEW, HarnessReviewInputs.NONE).withEntry(ENTRY);
        HarnessReviewFailed failed = new HarnessReviewFailed(REVIEW_ID, COMMIT, 2, "harness-prepare", "TEST-error",
                true, false).withEntry(ENTRY);

        assertNull(((PrepareHarnessReview) withoutField(prepare, "entry", ActionCommand.class)).entry());
        assertNull(((FinishHarnessReview) withoutField(finish, "entry", ActionCommand.class)).entry());
        assertNull(((HarnessReviewPrepared) withoutField(prepared, "entry", IntegrationEvent.class)).entry());
        assertNull(((HarnessReviewFailed) withoutField(failed, "entry", IntegrationEvent.class)).entry());
    }

    @Test
    void theEntryRoundTrips() throws Exception {
        HarnessReviewPrepared prepared = new HarnessReviewPrepared(REVIEW_ID, 7, COMMIT, 2,
                ReviewRunBinding.Kind.REVIEW, HarnessReviewInputs.NONE).withEntry(ENTRY);

        HarnessReviewPrepared back = (HarnessReviewPrepared) mapper.readValue(mapper.writeValueAsString(prepared),
                IntegrationEvent.class);

        assertEquals(ENTRY, back.entry());
    }

    @Test
    void everyWitherKeepsTheEntry() {
        ReviewAgents agents = new ReviewAgents(2, ReviewDepth.THOROUGH, 3).withSeparateRuns();
        PrepareHarnessReview prepare = prepare().withEntry(ENTRY).withAgents(agents);

        assertEquals(ENTRY, prepare.withMaxRepoAgents(1).entry());
        assertEquals(agents, prepare.withMaxRepoAgents(1).agents());
        assertEquals(agents, prepare.withEntry(HarnessAgentEntry.lead(1)).agents());
        assertEquals(ENTRY, prepare.withAgents(ReviewAgents.DEFAULT).entry());
        assertEquals(1, prepare.withMaxRepoAgents(1).maxRepoAgents());
    }

    /** A separate agent's run on a re-review lists the prior findings as reported: a REVIEW, never a RECONCILE. */
    @Test
    void aSeparateAgentCarriesPriorFindingsAsAReview() {
        dev.codespire.contract.review.PriorRun prior = new dev.codespire.contract.review.PriorRun("b".repeat(40),
                "TEST-summary", List.of(new dev.codespire.contract.review.PriorFinding("src/A.java", 3,
                        dev.codespire.contract.review.Severity.MAJOR, "TEST-finding", "TEST-thread")));

        PrepareHarnessReview separate = new PrepareHarnessReview(REVIEW_ID, REPO, 7, COMMIT, "TEST-context", "TEST-scm",
                prior, 2, ReviewRunBinding.Kind.REVIEW, null, null, HarnessAgentEntry.of("tests", 1));

        assertEquals(prior, separate.priorRun());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> new PrepareHarnessReview(
                REVIEW_ID, REPO, 7, COMMIT, "TEST-context", "TEST-scm", prior, 2, ReviewRunBinding.Kind.RECONCILE,
                null, null, HarnessAgentEntry.of("tests", 1)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> new PrepareHarnessReview(
                REVIEW_ID, REPO, 7, COMMIT, "TEST-context", "TEST-scm", prior, 2, ReviewRunBinding.Kind.REVIEW,
                null, null, HarnessAgentEntry.lead(1)), "the lead of a re-review reconciles");
    }

    @Test
    void anAbsentHarnessFlagIsTheApi() throws Exception {
        AgentsPlanned planned = new AgentsPlanned(REVIEW_ID, 7, COMMIT, 2, List.of("security"), true, null, null,
                "TEST-context", ReviewAgents.DEFAULT).withHarness();
        MergeFindings merge = new MergeFindings(REVIEW_ID, REPO, 7, COMMIT, 2, List.of(""), null, null, null,
                "TEST-scm").withHarness();

        assertTrue(planned.harness());
        assertTrue(merge.harness());
        assertFalse(((AgentsPlanned) withoutField(planned, "harness", IntegrationEvent.class)).harness());
        assertFalse(((MergeFindings) withoutField(merge, "harness", ActionCommand.class)).harness());
    }

    @Test
    void anAbsentVerdictsListIsEmpty() throws Exception {
        List<FindingVerdict> verdicts = List.of(new FindingVerdict("TEST-thread", "src/A.java", 3,
                FindingVerdict.Status.RESOLVED, "TEST-note"));
        AgentReviewGenerated answer = new AgentReviewGenerated(REVIEW_ID, 7, COMMIT, 2, null, 0, 1, null, null,
                false).withVerdicts(verdicts);

        assertEquals(verdicts, answer.verdicts());
        assertEquals(List.of(), ((AgentReviewGenerated) withoutField(answer, "verdicts", IntegrationEvent.class))
                .verdicts());
    }
}
