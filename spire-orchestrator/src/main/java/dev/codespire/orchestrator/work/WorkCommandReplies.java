package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.worksource.SlashCommand;
import dev.codespire.worksource.WorkSource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Tells an allowed person on the ticket why their command did nothing (artyomsv/code-spire#621). The receipt of the
 * delivery and the reply commit together, so a redelivery finds the receipt and adds no second reply. The reply never
 * quotes the comment: it is built from the command word and a reason the factory chose.
 */
@ApplicationScoped
public class WorkCommandReplies {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkSourceEffects effects;

    /** @param word the command as {@link SlashCommand} names it */
    record Refusal(String itemId, String channel, String delivery, String word, String reason) {}

    void refuse(Refusal refusal, WorkActivityPoller.Interval interval) {
        String id = refusal.itemId();
        // Building a client can cost a forge request, so it comes before the locks.
        boolean comments = sources.get(store.load(id).sourceId()).filter(WorkSourceRegistry.Source::enabled)
                .map(source -> sources.client(source).capabilities().contains(WorkSource.Capability.COMMENT)).orElse(false);
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                if (interval != null && !interval.current(c, id)) return;
                if (!WorkItemControl.receipt(c, id, refusal.channel(), refusal.delivery(), "command_refused:" + refusal.reason())) return;
                if (!comments) return;
                WorkItemEvent item = store.load(id);
                String text = text(refusal, item.gate(), UntrustedText.Markup.of(item.issue().ref().type()));
                effects.enqueueReply(c, new WorkSourceEffects.CommandReply(id, refusal.channel(), refusal.delivery(), text));
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    /** @param gate the item's decision now: its command is given only while a ticket can still answer it */
    static String text(Refusal refusal, WorkGate gate, UntrustedText.Markup markup) {
        String said = "The factory did not act on /" + refusal.word() + ". " + sentence(refusal.reason());
        if (!SlashCommand.answers(refusal.word()) || !WorkGateCommand.answerable(gate)) return said;
        return said + "\n\nThe decision is still open. To answer it, post this as the whole comment on this ticket:\n\n"
                + WorkGateCommand.block(WorkGateCommand.line(gate, refusal.word()), markup);
    }

    private static String sentence(String reason) {
        return switch (reason) {
            case "command_incomplete" -> "The command is not complete, or one of its values is wrong.";
            case "command_not_for_ticket" -> "This command works in a comment on the pull request, not on the ticket.";
            case "command_on_pull_request" -> "A comment on the pull request does not answer a decision. Answer it on the ticket or on the dashboard."
                    + " An approving review of the pull request can answer the decision to merge.";
            case "command_time_unknown" -> "The tracker did not say when the comment was written, so the short form cannot be used.";
            case "command_before_decision" -> "The comment is not newer than the open decision, so it may be about an earlier one.";
            case "no_open_decision" -> "No decision is open on this work item.";
            case "several_open_decisions" -> "More than one decision is open, so the short form does not say which one it answers.";
            case "gate_unknown" -> "The command names a decision that this work item does not have.";
            case "gate_binding_mismatch" -> "The command names another version of what is to be decided.";
            case "gate_changed" -> "The decision it names is already answered or replaced.";
            case "gate_expired" -> "The time to answer this decision has ended.";
            case "refusal_decision_required" -> "This decision is about protected files and is answered on the dashboard only.";
            case "item_not_active" -> "Work on this ticket is paused or has ended. The dashboard shows how to go on.";
            default -> "The decision could not be applied (" + reason + "). The dashboard shows the state of the work item.";
        };
    }
}
