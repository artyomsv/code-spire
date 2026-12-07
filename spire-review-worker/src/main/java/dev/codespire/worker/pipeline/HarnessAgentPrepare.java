package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.llm.AgentPlan;
import dev.codespire.llm.HarnessEntryInputs;
import dev.codespire.llm.HarnessReviewInputFiles;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.worker.adapters.WorkerScmClients;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A harness review's separate runs at the prepare (review agents, increment 3, Decisions 1 and 3). The planning prepare
 * (no entry, from an orchestrator that can hold separate runs) plans and, when an agent runs alone, announces the plan
 * instead of writing inputs; an entry's prepare writes that entry's inputs and what its finish needs. Anything else is
 * today's single run, which {@link HarnessReviewWorker} prepares unchanged.
 */
final class HarnessAgentPrepare {

    private final HarnessReviewWorker worker;

    HarnessAgentPrepare(HarnessReviewWorker worker) {
        this.worker = worker;
    }

    /** What one prepare read: the command, the pull request at its head and the capped context. */
    record Read(PrepareHarnessReview command, PullRequest pr, List<ContextItem> context) {
    }

    /** True when this prepare was a separate-runs one and is done; false for today's single run. */
    boolean handled(Read read, WorkerScmClients.Clients clients) {
        PrepareHarnessReview command = read.command();
        if (command.entry() != null) {
            prepareEntry(read, clients);
            return true;
        }
        ReviewAgents agents = command.agents();
        if (agents == null || !agents.separateRuns()) {
            return false;
        }
        AgentPlan plan = AgentPlan.forHarness(agents, read.context());
        if (!plan.fansOut()) {
            return false;
        }
        // No inputs and no claims: each entry is prepared on its own when the orchestrator dispatches it.
        worker.results.emit(new AgentsPlanned(command.reviewId(), command.prId(), command.commit(), command.round(),
                plan.separate(), plan.hasLead(command.kind()), List.of(), null, command.contextRef(), agents)
                .withHarness());
        return true;
    }

    /** Writes one entry's inputs; an entry the plan does not hold fails with {@link HarnessEntryInputs#NOT_PLANNED}. */
    private void prepareEntry(Read read, WorkerScmClients.Clients clients) {
        PrepareHarnessReview command = read.command();
        HarnessAgentEntry entry = command.entry();
        AgentPlan plan = AgentPlan.forHarness(command.agents(), read.context());
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(
                new HarnessEntryInputs.Review(read.pr(), read.context(), plan), entry, prior(command, clients));
        new HarnessScope(worker.idempotency, worker.scm).remember(command);
        new HarnessRules(worker.idempotency).remember(command, built.rules(),
                ReviewPromptBuilder.inputNotes(read.context()));
        new HarnessAgentClaims(worker.idempotency).remember(
                new HarnessAgentClaims.Stored(command.reviewId(), command.commit(), command.round(), entry),
                new HarnessAgentClaims.Facts(built.capAgents(), built.judgeOnly(), entryNotes(built)));
        worker.results.emit(new HarnessReviewPrepared(command.reviewId(), command.prId(), command.commit(),
                command.round(), command.kind(), built.inputs()).withEntry(built.entry()));
    }

    /**
     * The entry's own notes: its rule and agent files not sent, since each entry fills its own rules budget and the
     * round's rules claim keeps only the first entry's, then its path notes. The finish puts them on its answer.
     */
    private static List<String> entryNotes(HarnessEntryInputs.Built built) {
        List<String> notes = new ArrayList<>(built.rules().notes());
        notes.addAll(built.notes());
        return notes;
    }

    /**
     * The earlier review: numbered with its threads for the lead, which judges it; the plain list for a separate agent,
     * which only must not report it again. Null on a first review.
     */
    private HarnessReviewInputFiles.Prior prior(PrepareHarnessReview command, WorkerScmClients.Clients clients) {
        if (command.priorRun() == null || command.priorRun().findings().isEmpty()) {
            return null;
        }
        if (command.entry().leadEntry()) {
            return worker.prior(command, clients);
        }
        return new HarnessReviewInputFiles.Prior(command.priorRun().headCommit(), command.priorRun().findings(),
                Map.of(), false);
    }
}
