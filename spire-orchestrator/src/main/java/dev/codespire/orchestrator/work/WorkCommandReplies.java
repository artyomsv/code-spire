package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.worksource.SlashCommand;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import javax.sql.DataSource;

/**
 * Tells an allowed person on the ticket why their command did nothing (artyomsv/code-spire#621). The receipt of the
 * delivery and the reply commit together, so a redelivery finds the receipt and adds no second reply. The reply never
 * quotes the comment: it is built from the command word and a reason the factory chose. Nothing here reads the tracker:
 * an outage must not lose the reply, so {@link WorkSourceEffects} builds the client when it sends the row.
 *
 * <p>Everyone who can read the ticket can read the reply, and it names the command. So a reply is queued only when the
 * ticket's readers are known to be able to read the comment: {@link #ticketMayAnswer} is the one place that decides it, for
 * every caller. Any other command keeps its receipt and gets no reply. The comment can lose readers while the reply waits,
 * so the reply names it and {@link dev.codespire.worksource.WorkSource#reply} asks the tracker again just before the write.
 */
@ApplicationScoped
public class WorkCommandReplies {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkTicketComments comments;
    @Inject WorkClock clock;

    /**
     * @param word the command as {@link SlashCommand} names it
     * @param channel where the comment was written: {@link WorkTicketCommands#CHANNEL} for the ticket itself
     * @param openComment the id of the comment when everyone who reads that place can read it, as its adapter read it; null
     *                    when its readers are limited or not known, or its id is not
     */
    record Refusal(String itemId, String channel, String delivery, String word, String reason, String openComment) {}

    /** Where the reply is read: the tracker's markup, and the moment the decision is judged at. */
    record Reader(UntrustedText.Markup markup, Instant now) {}

    void refuse(Refusal refusal, WorkActivityPoller.Interval interval) {
        String id = refusal.itemId();
        WorkSourceRegistry.Source source = sources.get(store.load(id).sourceId()).orElse(null);
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                if (interval != null && !interval.current(c, id)) return;
                if (!WorkItemControl.receipt(c, id, refusal.channel(), refusal.delivery(), "command_refused:" + refusal.reason())) return;
                if (source == null || !source.enabled()) return;
                WorkItemEvent item = store.load(id);
                if (!ticketMayAnswer(refusal, item.issue().ref(), source)) return;
                Reader reader = new Reader(UntrustedText.Markup.of(item.issue().ref().type()), clock.now());
                comments.reply(c, new WorkTicketComments.Reply(id, refusal.channel(), refusal.delivery(), refusal.openComment(),
                        reply(refusal, item.gate(), reader)));
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    /**
     * Whether everyone who can read the ticket can read the comment. The ticket answers a comment on itself, and one on a
     * pull request only when both are in one repository of one forge, where the same people read both.
     */
    static boolean ticketMayAnswer(Refusal refusal, WorkIssueRef ticket, WorkSourceRegistry.Source source) {
        if (refusal.openComment() == null) return false;
        return WorkTicketCommands.CHANNEL.equals(refusal.channel())
                || source.type().pullRequestsHaveTheReadersOfTickets() && ticketIsInTheRepository(ticket, source);
    }

    /**
     * The stored kind, host and repository of the ticket's source against those of the repository the item builds in. The
     * tracker's own project id ties the ticket to the source; the source's client refuses to send when the forge gives that
     * name to another project. Two kinds that share no name are two providers, so they never match.
     */
    private static boolean ticketIsInTheRepository(WorkIssueRef ticket, WorkSourceRegistry.Source source) {
        return ticket.type() == source.type() && ticket.origin().equals(source.origin()) && ticket.projectId().equals(source.projectId())
                && source.type().name().equals(source.scm().name()) && source.origin().equals(source.forgeOrigin())
                && source.scope().equals(source.repository().full());
    }

    /** @param gate the item's decision now: its commands are given only while a ticket can still answer it */
    static WorkSourceEffects.Intent reply(Refusal refusal, WorkGate gate, Reader reader) {
        String said = "The factory did not act on /" + refusal.word() + ". " + sentence(refusal.reason());
        WorkInvitation offered = WorkGateCommand.answerable(gate, reader.now()) ? offered(refusal, gate, reader) : null;
        return new WorkSourceEffects.Intent(WorkSourceEffects.Kind.COMMENT, said, offered);
    }

    /** The command the person typed, or both when the word answers nothing. A lost step can only be stopped. */
    private static WorkInvitation offered(Refusal refusal, WorkGate gate, Reader reader) {
        if (WorkStepAssembly.CHECKPOINT_LOST.equals(refusal.reason()))
            return WorkGateCommand.invitation(gate, SlashCommand.REJECT, reader.markup());
        if (SlashCommand.answers(refusal.word())) return WorkGateCommand.invitation(gate, refusal.word(), reader.markup());
        return WorkGateCommand.invitation(gate, reader.markup(), reader.now());
    }

    private static String sentence(String reason) {
        return switch (reason) {
            case "command_incomplete" -> "The command is not complete, or one of its values is wrong.";
            case "command_not_for_ticket" -> "This command works in a comment on the pull request, not on the ticket.";
            case "command_on_pull_request" -> "A comment on the pull request does not answer a decision. Answer it on the ticket or on the dashboard."
                    + " An approving review of the pull request can answer the decision to merge.";
            case WorkTicketCommands.LAND_MUST_NAME -> "This decision merges a pull request that a person worked on. The short form does"
                    + " not say which commit it approves, so the approval must be the complete command.";
            case "land_checks_required" -> "The checks do not allow this merge yet. Every check must have ended without a failure. For a"
                    + " commit that the factory did not verify, at least one must have succeeded; skipped and neutral checks do not count."
                    + " If the repository has no checks, merge the pull request by hand. The decision stays open: comment again after the"
                    + " checks succeeded.";
            case "command_time_unknown" -> "The tracker did not say when the comment was written, so the short form cannot be used.";
            case "command_before_decision" -> "The short form counts only from " + WorkTicketCommands.CLOCK_ALLOWANCE.toSeconds()
                    + " seconds after a decision opens, because two clocks can differ. The comment may be about an earlier decision.";
            case "no_open_decision" -> "No decision is open on this work item.";
            case "several_open_decisions" -> "More than one decision is open, so the short form does not say which one it answers.";
            case "gate_unknown" -> "The command names a decision that this work item does not have.";
            case "gate_binding_mismatch" -> "The command names another version of what is to be decided.";
            case "gate_changed" -> "The decision it names is already answered or replaced.";
            case "gate_expired" -> "The time to answer this decision has ended.";
            case "refusal_decision_required" -> "This decision is about protected files and is answered on the dashboard only.";
            case WorkStepAssembly.CHECKPOINT_LOST -> "The work this step continues from is lost, so the step cannot run again."
                    + " Reject the decision to stop.";
            case WorkRetryStores.SILENT -> "The build store that has this build gives no answer, so the build cannot be tried again now."
                    + " The decision stays open. Comment again when the store answers.";
            case "item_not_active" -> "Work on this ticket is paused or has ended. The dashboard shows how to go on.";
            default -> "The decision could not be applied (" + reason + "). The dashboard shows the state of the work item.";
        };
    }
}
