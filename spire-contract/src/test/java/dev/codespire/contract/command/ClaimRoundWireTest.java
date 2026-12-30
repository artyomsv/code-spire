package dev.codespire.contract.command;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The claim round of a command (artyomsv/code-spire#783): kept by every wither, and 0 from an older orchestrator. */
class ClaimRoundWireTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String HEAD = "a".repeat(40);
    private static final GenerateReview GENERATE = new GenerateReview("TEST-review", REPO, 7L, HEAD, null, 1, null, null, null)
            .withClaimRound(3);
    private static final MergeFindings MERGE = new MergeFindings("TEST-review", REPO, 7L, HEAD, 3, List.of(), List.of(), null,
            List.of(), null).withClaimRound(3);
    private static final PostComments POST = new PostComments("TEST-review", REPO, 7L, HEAD,
            new ReviewResult(List.of(), "TEST summary", null), null).withClaimRound(3);

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void everyWitherKeepsIt() {
        assertEquals(3, GENERATE.withLensAdditions(null).withAgents(ReviewAgents.DEFAULT).withReviewRound(null).claimRound());
        assertEquals(3, MERGE.withHarness().withReviewRound(null).claimRound());
        assertEquals(3, POST.withDeclined(List.of()).withSuppressedCount(1).withRunToken("TEST-run").withVerdictLabels(true)
                .withVerdict(ReviewVerdict.COMMENT, ReviewVerdict.COMMENT, false).withScmCredential(null).claimRound());
    }

    @Test
    void aCommandOfAnOlderOrchestratorSharesTheClaimsOfItsCommit() throws Exception {
        for (ActionCommand sent : List.of(GENERATE, MERGE, POST)) {
            ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(sent));
            assertEquals(3, json.remove("claimRound").intValue());
            ActionCommand read = mapper.treeToValue(json, ActionCommand.class);
            assertEquals(0, switch (read) {
                case GenerateReview command -> command.claimRound();
                case MergeFindings command -> command.claimRound();
                case PostComments command -> command.claimRound();
                default -> throw new AssertionError(read);
            });
        }
    }
}
