package dev.codespire.runworker;

import dev.codespire.harness.HarnessInvocation;

/**
 * Which publisher a unit runs, and so which instruction its agent's prompt ends with ({@link RunUnitBuilder}). A
 * review is read-only like a draft, and its agent also loads no guidance from the checkout: that is the pull request's
 * head, whose guidance files are part of the change under review (review of PR #368, security/H-1).
 */
enum UnitTopology {
    CONTINUOUS("spire-publish"), HELD("spire-publish-held"), READ_ONLY(PublisherEnvironments.READ_ONLY_COMMAND),
    REVIEW(PublisherEnvironments.READ_ONLY_COMMAND);

    private final String publisherCommand;

    UnitTopology(String publisherCommand) {
        this.publisherCommand = publisherCommand;
    }

    String publisherCommand() {
        return publisherCommand;
    }

    String prompt(String dispatched) {
        return this == READ_ONLY || this == REVIEW ? AgentPrompts.withReadOnlyInstruction(dispatched)
                : AgentPrompts.withCommitInstruction(dispatched);
    }

    HarnessInvocation.ProjectGuidance guidance() {
        return this == REVIEW ? HarnessInvocation.ProjectGuidance.IGNORED : HarnessInvocation.ProjectGuidance.LOADED;
    }
}
