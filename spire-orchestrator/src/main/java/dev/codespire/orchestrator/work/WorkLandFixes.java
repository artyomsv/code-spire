package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkLimitStop;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The land fix in progress (M4 land, spec §7.5, A7): the land attempt that asked for it, the pull request and branch it
 * fixes, the head it starts from and must still find on the forge, and what its run is told. Read under the item lock by
 * the run dispatcher and by delivery. The payload is encrypted on the effect row, because a check summary may quote source.
 */
@ApplicationScoped
public class WorkLandFixes {
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject WorkReviewFixes reviewFixes;

    /**
     * What the land effect hands a fix.
     *
     * @param baseTip the pull request's base as the land effect read it, for a conflict or a branch behind; null for a
     *     failed check, whose fix merges nothing, so no path is excused as the base's
     */
    public record Payload(String baseBranch, String baseTip, String instruction) {}

    /**
     * @param effect the land attempt that requested the fix
     * @param approvedHead the head the fix clones from the forge, and the remote head its push expects (A7)
     * @param branch the item branch: the fix clones it and pushes to it
     * @param baseBranch the pull request's base, which the fix may never push to and whose tip the run unit fetches
     * @param runs the runs this fix has claimed, so a verify retry inside it is told only its own verify's findings
     */
    public record Fix(UUID effect, String reason, String approvedHead, PullRequestRef pullRequest, String branch, String baseBranch,
                      String baseTip, String payload, Set<String> runs) {}

    /**
     * The current generation's fix of its delivered pull request, while one is in progress: a land fix, or a review fix
     * ({@link WorkReviewFixes}, artyomsv/code-spire#623), which builds, verifies and pushes the same way. At most one of
     * the two is in progress, since a review fix ends the land fix it follows. Caller holds the item lock.
     */
    public Optional<Fix> current(Connection c, List<EventEnvelope> history) throws SQLException {
        List<WorkItemEvent> facts = history.stream().map(event -> (WorkItemEvent) event.payload()).toList();
        if (!WorkItemLifecycle.landFixInProgress(facts)) return reviewFixes.current(c, history);
        WorkItemEvent requested = request(facts);
        UUID effect = requested.progress().attemptId();
        Set<String> runs = runs(facts, requested);
        try (PreparedStatement ps = c.prepareStatement("SELECT approved_head,fix_payload FROM work_land_effect WHERE effect_id=? AND state='fixing'"
                + " AND work_item_id=? AND generation=? AND pr_number=? AND approved_head=? AND reason=?")) {
            ps.setObject(1, effect);
            ps.setString(2, requested.workItemId());
            ps.setLong(3, requested.generation());
            ps.setLong(4, requested.progress().execution().pullRequest().number());
            ps.setString(5, requested.progress().execution().head());
            ps.setString(6, requested.reason());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("The land fix of attempt " + effect + " has no fixing effect row");
                Payload payload = decode(effect, rs.getBytes(2));
                String head = lease(facts, requested, rs.getString(1));
                String instruction = instruction(payload, requested.reason(), head);
                return Optional.of(new Fix(effect, requested.reason(), head, requested.progress().execution().pullRequest(),
                        requested.control().branch(), payload.baseBranch(), payload.baseTip(), instruction, runs));
            }
        }
    }

    static Set<String> runs(List<WorkItemEvent> facts, WorkItemEvent requested) {
        Set<String> runs = new HashSet<>();
        boolean after = false;
        for (WorkItemEvent event : facts) {
            if (event == requested) after = true;
            else if (after && "BUILD_DISPATCH_CLAIMED".equals(event.milestone()) && event.control() != null && event.control().runId() != null)
                runs.add(event.control().runId());
        }
        return Set.copyOf(runs);
    }

    static WorkItemEvent request(List<WorkItemEvent> facts) {
        return facts.get(lastRequest(facts));
    }

    /** Dispatch replaces control, so recover the durable lease from this request's own event span. */
    static String lease(List<WorkItemEvent> facts, WorkItemEvent request, String original) {
        for (WorkItemEvent event : facts.reversed()) {
            if (event == request) break;
            if ("OPERATOR_RESUMED".equals(event.milestone()) && "build".equals(event.phase()))
                return event.control().observedHead();
        }
        return original;
    }

    /**
     * The base commits that the land fixes of this approved head were told to merge. A fix that a limit stopped before it
     * could run merged none. Caller holds the item lock, or only looks.
     */
    Set<String> mergedBases(Connection c, WorkItemEvent item, String head) throws SQLException {
        Set<String> bases = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT effect_id,fix_payload FROM work_land_effect WHERE work_item_id=?"
                + " AND generation=? AND approved_head=? AND fix_payload IS NOT NULL AND NOT COALESCE(note,'') = ANY(?)")) {
            WorkReviewFixHeads.bind(ps, item, head);
            ps.setArray(4, c.createArrayOf("text", WorkLimitStop.FIX_STOPS.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Payload payload = decode(rs.getObject(1, UUID.class), rs.getBytes(2));
                    if (payload.baseTip() != null) bases.add(payload.baseTip());
                }
            }
        }
        return bases;
    }

    private static int lastRequest(List<WorkItemEvent> facts) {
        for (int index = facts.size() - 1; index >= 0; index--) if ("LAND_FIX_REQUESTED".equals(facts.get(index).milestone())) return index;
        throw new IllegalStateException("A land fix in progress has no request");
    }

    /** What the fix run's prompt gains after the task. */
    public static String promptSection(Fix fix) {
        // A review fix's payload is its whole section: the targets, how to leave one, and the summary it must write.
        if (WorkReviewFixes.REASON.equals(fix.reason())) return fix.payload();
        String checkout = fix.baseTip() == null ? "which is checked out at the selected pull request head."
                : "which is checked out at a merge the build made: its first parent is the selected pull request head, its second the base.";
        return "\n\nThe forge refused to merge this task's pull request. This build fixes it on the pull request's own branch, "
                + checkout + "\n" + fix.payload();
    }

    /** The fix for one refusal: the failed checks to make pass, or the base to merge in. */
    static Payload payload(String reason, PullRequestLander.LandState pr) {
        String base = pr.baseBranch();
        return switch (reason) {
            case "land_checks_failed" -> new Payload(base, null, failedChecks(pr.checks()));
            case "land_conflict", "land_branch_behind" ->
                    new Payload(base, pr.baseSha(), mergeInstruction(reason, base, pr.headSha(), pr.baseSha()));
            default -> throw new IllegalArgumentException("Not a land fix reason " + reason);
        };
    }

    /** Merge instructions are made new, never edited: a stored text can be of an older version and names the head of its day. */
    static String instruction(Payload stored, String reason, String head) {
        return stored.baseTip() == null ? stored.instruction() : mergeInstruction(reason, stored.baseBranch(), head, stored.baseTip());
    }

    private static String mergeInstruction(String reason, String base, String head, String baseTip) {
        return "The pull request " + ("land_conflict".equals(reason) ? "conflicts with" : "is behind") + " its base branch " + base
                + ".\n" + MergedBasePrompt.of(head, baseTip);
    }

    private static String failedChecks(PullRequestLander.CheckSummary checks) {
        StringBuilder text = new StringBuilder("These checks failed on the pull request. Change the code so they pass, and commit the change.\n");
        List<PullRequestLander.FailedCheck> failed = checks == null ? List.of() : checks.failed();
        for (PullRequestLander.FailedCheck check : failed) {
            text.append("\nCheck: ").append(check.name()).append(" (").append(check.conclusion()).append(')');
            if (check.title() != null && !check.title().isBlank()) text.append("\nTitle: ").append(check.title());
            if (check.summary() != null && !check.summary().isBlank()) text.append("\nSummary:\n").append(check.summary());
            for (String annotation : check.annotations()) text.append("\n- ").append(annotation);
            text.append('\n');
        }
        return text.toString();
    }

    byte[] encode(UUID effect, Payload payload) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(payload), aad(effect)); }
        catch (IOException failure) { throw new IllegalStateException("Cannot encode the land fix of " + effect, failure); }
    }

    private Payload decode(UUID effect, byte[] stored) {
        if (stored == null) throw new IllegalStateException("The land fix of " + effect + " carries no payload");
        try { return mapper.readValue(encryption.decrypt(stored, aad(effect)), Payload.class); }
        catch (IOException failure) { throw new IllegalStateException("Cannot read the land fix of " + effect, failure); }
    }

    private static String aad(UUID effect) {
        return "work-land-fix:" + effect;
    }
}
