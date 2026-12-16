package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.RepositoryPermissionSource;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.RepositoryPermission;
import dev.codespire.llm.FollowUpAnswer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Round-aware re-review, slice 3: a reply withdraws a finding only for a person with push access. */
class ReplyDecisionsTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final Author DEV = Author.of("TEST-id-9", "TEST-dev", "TEST Dev");
    private static final RepositoryPermissionSource PERMISSIONS = (repository, id) -> new RepositoryPermission(
            "TEST-reader".equals(id) ? RepositoryPermission.State.CANNOT_PUSH : RepositoryPermission.State.CAN_PUSH,
            "TEST");

    private static ReplyTrust trust() {
        return new ReplyTrust(PERMISSIONS, REPO, "TEST-bot");
    }

    @Test
    void aTrustedWithdrawalIsADecline() {
        assertEquals(new Decline(Decline.Source.REPLY, "TEST-id-9", "TEST-dev"),
                ReplyDecisions.of(FollowUpAnswer.Decision.WITHDRAWN, ReplyDecisions.decider(DEV, trust())));
    }

    @Test
    void anUntrustedWithdrawalIsNone() {
        assertNull(ReplyDecisions.of(FollowUpAnswer.Decision.WITHDRAWN,
                ReplyDecisions.decider(Author.of("TEST-reader", "TEST-reader", "TEST Reader"), trust())));
    }

    @Test
    void aBotAuthorIsNone() {
        assertNull(ReplyDecisions.decider(Author.of("TEST-bot", "TEST-bot", "TEST Bot"), trust()));
    }

    @Test
    void standsIsNone() {
        assertNull(ReplyDecisions.of(FollowUpAnswer.Decision.STANDS, ReplyDecisions.decider(DEV, trust())));
        assertNull(ReplyDecisions.of(FollowUpAnswer.Decision.NONE, ReplyDecisions.decider(DEV, trust())));
    }

    /** A fix the person reports is checked by the next review, never closed as declined (artyomsv/code-spire#569). */
    @Test
    void fixedIsNone() {
        assertNull(ReplyDecisions.of(FollowUpAnswer.Decision.FIXED, ReplyDecisions.decider(DEV, trust())));
    }

    @Test
    void noAuthorIsNone() {
        assertNull(ReplyDecisions.decider(null, trust()));
    }

    @Test
    void aStoredDeciderReadsBack() {
        Decline decider = ReplyDecisions.decider(DEV, trust());

        assertEquals(decider, ReplyDecisions.read(ReplyDecisions.stored(decider)));
        assertNull(ReplyDecisions.read(null));
    }
}
