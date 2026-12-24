package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Whose comment a ticket may answer: only one that everyone who reads the ticket can read too (artyomsv/code-spire#621). */
class WorkReplyReadersTest {
    private static final String FORGE = "https://test-forge.invalid", ELSEWHERE = "https://test-elsewhere.invalid";
    private static final String REPOSITORY = "TEST-work/TEST-repository";

    /** Where the tickets live: the kind, the host, the project's stable id and its name. */
    private record Tickets(WorkSourceType type, String origin, String projectId, String scope) {
        WorkIssueRef ticket() { return new WorkIssueRef(type, origin, projectId, "50001"); }

        /** The source of these tickets for a repository on {@link #FORGE}. */
        WorkSourceRegistry.Source of(ScmType forge) {
            return new WorkSourceRegistry.Source(UUID.randomUUID(), "TEST-source", type, origin, projectId, scope, UUID.randomUUID(),
                    UUID.randomUUID(), true, true, new WorkSourceRegistry.Version(1, 1, 1), null, null, forge, FORGE,
                    new RepoRef("TEST-work", "TEST-repository"), List.of());
        }
    }

    private static final Tickets SAME_REPOSITORY = new Tickets(WorkSourceType.GITHUB, FORGE, "10001", REPOSITORY);
    private static final Tickets JIRA = new Tickets(WorkSourceType.JIRA, ELSEWHERE, "20002", "TEST");

    private static WorkCommandReplies.Refusal comment(String channel, boolean unrestricted) {
        return new WorkCommandReplies.Refusal("TEST-item", channel, "TEST-1", "reject", "TEST-reason", unrestricted ? "70001" : null);
    }

    private static boolean pullRequestAnswered(Tickets tickets, ScmType forge) {
        return WorkCommandReplies.ticketMayAnswer(comment("scm", true), tickets.ticket(), tickets.of(forge));
    }

    @Test
    void aPullRequestIsAnsweredOnATicketOfItsOwnRepository() {
        assertTrue(pullRequestAnswered(SAME_REPOSITORY, ScmType.GITHUB));
    }

    @Test
    void aPullRequestIsNotAnsweredInAnotherTracker() {
        assertFalse(pullRequestAnswered(JIRA, ScmType.GITHUB));
        assertFalse(pullRequestAnswered(JIRA, ScmType.BITBUCKET_CLOUD));
    }

    /** One name can stand for two repositories: on two hosts, and on two kinds of forge. */
    @Test
    void aSharedNameIsNotTheSameRepository() {
        assertFalse(pullRequestAnswered(new Tickets(WorkSourceType.GITHUB, ELSEWHERE, "10001", REPOSITORY), ScmType.GITHUB));
        assertFalse(pullRequestAnswered(SAME_REPOSITORY, ScmType.GITLAB));
    }

    @Test
    void aPullRequestIsNotAnsweredInAnotherRepositoryOfItsForge() {
        assertFalse(pullRequestAnswered(new Tickets(WorkSourceType.GITHUB, FORGE, "10002", "TEST-work/TEST-other"), ScmType.GITHUB));
    }

    /** The ticket was read in another project than the one the source names now. */
    @Test
    void aTicketOfAnotherProjectIsNotAnswered() {
        WorkIssueRef moved = new WorkIssueRef(WorkSourceType.GITHUB, FORGE, "10002", "50001");
        assertFalse(WorkCommandReplies.ticketMayAnswer(comment("scm", true), moved, SAME_REPOSITORY.of(ScmType.GITHUB)));
    }

    /** A guest of a private GitLab project reads the issue and not the merge request. */
    @Test
    void aForgeWithSeparateReadersIsNotAnsweredInTheSameProject() {
        assertFalse(pullRequestAnswered(new Tickets(WorkSourceType.GITLAB, FORGE, "10001", REPOSITORY), ScmType.GITLAB));
    }

    @Test
    void aCommentOnTheTicketIsAnsweredThereInEveryTracker() {
        for (Tickets tickets : List.of(SAME_REPOSITORY, JIRA, new Tickets(WorkSourceType.GITLAB, FORGE, "10001", REPOSITORY)))
            assertTrue(WorkCommandReplies.ticketMayAnswer(comment("tracker", true), tickets.ticket(), tickets.of(ScmType.GITHUB)), tickets.toString());
    }

    @Test
    void aRestrictedCommentIsAnsweredNowhere() {
        for (String channel : List.of("tracker", "scm"))
            assertFalse(WorkCommandReplies.ticketMayAnswer(comment(channel, false), SAME_REPOSITORY.ticket(), SAME_REPOSITORY.of(ScmType.GITHUB)), channel);
    }
}
