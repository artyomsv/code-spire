package dev.codespire.contract.command;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A held post loses only its credential, and a retry puts one back with every other component as sent (V142). */
class PostCommentsCredentialTest {

    @Test
    void withScmCredentialChangesTheCredentialAlone() {
        DecidedFinding decided = new DecidedFinding("TEST-1", "src/A.java", 3, Severity.MAJOR, "TEST message",
                FindingVerdict.Status.ACKNOWLEDGED, "TEST note", null);
        PostComments sent = new PostComments("TEST-review", new RepoRef("TEST-owner", "TEST-repo"), 7L,
                "a".repeat(40), new ReviewResult(List.of(), "TEST summary", null), "TEST-credential",
                List.of(), "TEST-summary-ref", 2)
                .withVerdict(ReviewVerdict.REQUEST_CHANGES, ReviewVerdict.COMMENT, false)
                .withRunToken("TEST-run")
                .withVerdictLabels(true)
                .withDeclined(List.of(decided))
                .withClaimRound(4);

        PostComments held = sent.withScmCredential(null);

        assertNull(held.scmCredential());
        assertEquals(sent, held.withScmCredential("TEST-credential"), "every other component is carried through");
    }
}
