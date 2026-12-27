package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.worksource.SlashCommand;
import dev.codespire.worksource.WorkSourceActivity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * A person's comment on the ticket (artyomsv/code-spire#621, artyomsv/code-spire#614). No comment here suspends the
 * item. Only a command answers a decision, and only from an allowed person; every other command of an allowed person is
 * refused, with a reply when everyone can read the comment. The state table is in docs/factory/AUTONOMY.md, "Comments and commands on the ticket".
 */
@ApplicationScoped
public class WorkTicketCommands {
    /** The channel of a comment on the ticket itself. */
    static final String CHANNEL = "tracker";
    /**
     * How far the tracker's clock may run ahead of this one. The tracker stamps a comment and the factory stamps a
     * decision, so only a comment later than the decision by more than this counts as written after it.
     */
    static final Duration CLOCK_ALLOWANCE = Duration.ofSeconds(30);
    /** After a person took the pull request over, only a command that names the land decision may approve it. */
    static final String LAND_MUST_NAME = "land_command_must_name";

    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkItemControl control;
    @Inject WorkCommandReplies replies;
    @Inject DataSource dataSource;
    @Inject WorkClock clock;

    record Comment(WorkItemEvent item, WorkSourceRegistry.Source source, WorkSourceActivity activity, WorkActivityPoller.Interval interval) {
        String id() { return item.workItemId(); }

        /** An older gateway sends a complete command with no word. */
        String word() {
            if (activity.command() != null) return activity.command().word();
            if (activity.answer() == null) return null;
            return activity.answer().approve() ? SlashCommand.APPROVE : SlashCommand.REJECT;
        }
    }

    /** The decision a command answers, or why it answers none. */
    private record Bound(WorkGate gate, boolean approve, String refusal) {
        static Bound refused(String reason) { return new Bound(null, false, reason); }
    }

    void accept(Comment comment) {
        boolean machine = machine(comment);
        String recorded = recordedOnly(comment, machine);
        if (recorded != null) {
            control.trackerComment(receipt(comment, recorded), comment.interval());
            return;
        }
        Bound bound = SlashCommand.answers(comment.word()) ? bind(comment) : Bound.refused("command_not_for_ticket");
        String refusal = bound.refusal() == null ? answer(comment, bound) : bound.refusal();
        if (refusal == null) return;
        // The factory's own account never gets a reply, or two factories on one ticket could answer each other.
        if (machine) control.trackerComment(receipt(comment, "command_refused:" + refusal), comment.interval());
        else replies.refuse(new WorkCommandReplies.Refusal(comment.id(), CHANNEL, comment.activity().id(), comment.word(), refusal,
                comment.activity().unrestricted() ? comment.activity().id() : null), comment.interval());
    }

    /** The receipt of a comment that is no command of an allowed person on an item the factory started; null when it is one. */
    private static String recordedOnly(Comment comment, boolean machine) {
        WorkSourceActivity activity = comment.activity();
        // A person may share the factory's account: its complete command still counts, its bare one does not.
        if (machine && activity.answer() == null) return "recorded_machine";
        if (comment.word() == null) return "recorded_comment";
        if (activity.actorId() == null || !comment.source().allowedActors().contains(activity.actorId())) return "command_not_allowed";
        if ("retired".equals(comment.item().workflowStatus())) return "already_retired";
        return started(comment.item()) ? null : "not_admitted";
    }

    /** Whether the factory ever admitted this item: no profile was selected, or intake refused it. */
    private static boolean started(WorkItemEvent item) {
        return item.admittedProfile() != null
                && !("intake".equals(item.phase()) && "not_eligible".equals(item.workflowStatus()));
    }

    private Bound bind(Comment comment) {
        WorkSourceActivity.GateAnswer answer = comment.activity().answer();
        if (answer != null) return bindNamed(comment, answer);
        if (!comment.activity().command().bare()) return Bound.refused("command_incomplete");
        return bindOnlyOpen(comment);
    }

    private Bound bindNamed(Comment comment, WorkSourceActivity.GateAnswer answer) {
        WorkGate gate;
        try { gate = transitions.gateFromHistory(comment.id(), answer.gateId()); }
        catch (NotFoundException absent) { return Bound.refused("gate_unknown"); }
        if (gate.generation() != answer.generation() || !Objects.equals(gate.artifact(), answer.artifact()))
            return Bound.refused("gate_binding_mismatch");
        return new Bound(gate, answer.approve(), null);
    }

    /**
     * The short form binds what is open now: the gate, its version and its artifact, which the answer checks again under
     * the item lock. The comment must be written after the decision opened, as far as two clocks can tell
     * ({@link #writtenAfter}). Only the complete command says which text its writer read.
     */
    private Bound bindOnlyOpen(Comment comment) {
        boolean approve = SlashCommand.APPROVE.equals(comment.word());
        WorkGate answered = answeredBy(comment);
        if (answered != null) return new Bound(answered, approve, null);
        WorkItemEvent item = store.load(comment.id());
        if ("suspended".equals(item.workflowStatus())) return Bound.refused("item_not_active");
        WorkGate gate = item.gate();
        if (gate == null || !"OPEN".equals(gate.state())) return Bound.refused("no_open_decision");
        if (openDecisions(comment.id()) != 1) return Bound.refused("several_open_decisions");
        if (gate.refusal() != null) return Bound.refused("refusal_decision_required");
        // Only the complete command says which head its writer read, and this approval merges it.
        if (approve && "land".equals(gate.phase()) && WorkContinuedLand.continued(store.history(comment.id())))
            return Bound.refused(LAND_MUST_NAME);
        if (comment.activity().occurredAt() == null) return Bound.refused("command_time_unknown");
        if (!writtenAfter(comment.activity().occurredAt(), gate.openedAt())) return Bound.refused("command_before_decision");
        return new Bound(gate, approve, null);
    }

    /**
     * A comment exists when it arrives here, so its time is never later than now, whatever the tracker says. A comment
     * from before the decision passes only when the tracker's clock is ahead by more than the allowance and the delivery
     * is late by more than the allowance too.
     */
    private boolean writtenAfter(Instant written, Instant opened) {
        Instant now = clock.now();
        Instant latest = written.isAfter(now) ? now : written;
        return latest.isAfter(opened.plus(CLOCK_ALLOWANCE));
    }

    /** The gate this same comment answered before its receipt was written: a redelivery must not look like a second answer. */
    private WorkGate answeredBy(Comment comment) {
        return store.history(comment.id()).reversed().stream().map(event -> ((WorkItemEvent) event.payload()).gate())
                .filter(gate -> gate != null && comment.activity().id().equals(gate.answerKey()) && CHANNEL.equals(gate.channel()))
                .findFirst().orElse(null);
    }

    /** @return why the answer was refused, or null when it is settled here */
    private String answer(Comment comment, Bound bound) {
        WorkGate gate = bound.gate();
        WorkSourceActivity activity = comment.activity();
        WorkItemTransitions.Outcome result = transitions.answer(new ResolveGate(gate.id(), gate.version(), activity.id(), bound.approve(), null,
                activity.actorId(), ResolveGate.Channel.TRACKER, gate.generation(), gate.artifact()), null, comment.interval());
        // Refused for good, although it is a 503: the person comments again when the store answers. An outage lasts hours,
        // and a comment that is tried again meanwhile is lost with its message, or keeps every later one waiting.
        if (WorkRetryStores.SILENT.equals(result.reason())) return result.reason();
        if (result.status() >= 500) throw new ServiceUnavailableException(result.reason());
        if ("activity_interval_ended".equals(result.reason())) return null;
        // 403: the person left the allowlist while the answer was read, so they are told nothing.
        if (result.status() != 200 && result.status() != 403) return result.reason();
        control.trackerComment(receipt(comment, "gate_answer:" + result.reason()), null);
        return null;
    }

    private static WorkItemControl.TrackerReceipt receipt(Comment comment, String outcome) {
        return new WorkItemControl.TrackerReceipt(comment.id(), comment.activity().id(), outcome);
    }

    /** The tracker writer recorded with the item, or the account the source writes with now. */
    private boolean machine(Comment comment) {
        String actor = comment.activity().actorId();
        if (actor == null || actor.isBlank()) return false;
        if (comment.item().control() != null && comment.item().control().trackerMachine(actor)) return true;
        return count("SELECT count(*) FROM scm_provider WHERE id=? AND bot_account_id=?", comment.source().accountId(), actor) > 0;
    }

    private long openDecisions(String id) {
        return count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id);
    }

    private long count(String sql, Object... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getLong(1); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
