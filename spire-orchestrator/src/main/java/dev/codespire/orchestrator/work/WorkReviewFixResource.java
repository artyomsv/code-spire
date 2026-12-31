package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.secrets.SecretScrub;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/** The review fix rounds of a work item (artyomsv/code-spire#623), as the item's journey shows them. */
@Path("/api/work-items/{id}/review-fixes")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class WorkReviewFixResource {
    @Inject WorkPushAgain pushes;
    @Inject io.quarkus.security.identity.SecurityIdentity identity;
    @Inject WorkItemStore store;
    @Inject WorkReviewFixRows rows;
    @Inject CheckLogNotices logNotices;
    @Inject WorkCheckHandoffs handoffs;

    /**
     * One batch: the round, the head the review held, what the batch was asked to fix, the last run that fixed it and the
     * last verify outcome inside the batch, the head the next review saw and how many targets it still holds, what the
     * fixer left, and why the item was handed over.
     *
     * @param runIds every run of the batch in the order they were dispatched, a retried one included; {@code runId} is the last
     * @param superseded the round no longer occupies its head. Recheck sets this only when its replacement starts.
     */
    public record Round(String id, int round, long pullRequest, String reviewedHead, String fixedHead, String state, String reason,
                        String note, List<WorkReviewFixPrompt.Target> targets, List<WorkReviewFixPrompt.Left> left, Integer stillOpen,
                        boolean sameModel, Instant createdAt, String runId, String verification, String targetKind,
                        boolean superseded, List<String> runIds, List<Outstanding> outstanding, String waitingHead) {}

    public record Handoff(String head, List<Outstanding> checks) {}

    /** Only CI-definition names from diagnosis. Neither diagnostics nor LEFT text are display data. */
    public record Outstanding(int number, String name, CheckCause cause, String explanation) {
        static Outstanding of(int number, String name, CheckCause cause) {
            if (cause == null) cause = CheckCause.UNKNOWN;
            if (name == null || name.length() > 160 || !name.matches("[A-Za-z0-9][A-Za-z0-9 ._()+/,-]*")
                    || !name.equals(CheckDiagnostics.clean(SecretScrub.none(), name))
                    || name.matches("(?i).*(bearer |password|token|secret|gh[pousr]_|_pat_|[a-z0-9_]{32}).*"))
                name = "Check " + number;
            String explanation = switch (cause) {
                case UNKNOWN -> "The cause is unknown.";
                case CODE -> "A test or source check failed.";
                default -> cause.explanation();
            };
            return new Outstanding(number, name, cause, explanation);
        }
    }

    /**
     * The item's review fix state and its rounds.
     *
     * @param inProgress a review fix holds the pull request. Readmission stays blocked
     * @param handedOver a review fix handed the item to the operator: Recheck observes the review again
     * @param stoppable Stop may end the item now, through {@code POST /api/work-items/{id}/stop-land}
     * @param publishedReview a suspended review can continue on the fix's delivered pull request
     * @param logNotice the latest read of failed checks met logs longer than the CI log limit; null when they fitted
     * @param generation the attempt of the item that the rounds are of
     */
    public record View(boolean inProgress, boolean handedOver, boolean stoppable, boolean publishedReview, List<Round> rounds,
                       CheckLogNotice logNotice, WorkPushAgain.Opportunity pushAgain, long generation, long sequence, Handoff handoff) {}

    @jakarta.ws.rs.POST
    @Path("/push-again")
    @RolesAllowed("spire-admin")
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response pushAgain(@PathParam("id") String id, WorkPushAgain.Opportunity expected) {
        String subject = dev.codespire.orchestrator.security.OidcSubjects.of(identity);
        if (subject.isBlank()) throw new jakarta.ws.rs.ForbiddenException();
        if (expected == null || expected.fixId() == null || expected.parkedAttemptId() == null || expected.revision() < 1)
            throw new jakarta.ws.rs.BadRequestException();
        var result = pushes.push(id, expected, subject);
        return jakarta.ws.rs.core.Response.status(result.status()).entity(result.body()).build();
    }

    /** What a batch's span holds: its runs and its last verify outcome. */
    private record Span(List<String> runIds, String verification) {
        String lastRun() { return runIds.isEmpty() ? null : runIds.getLast(); }
    }

    @GET
    public View get(@PathParam("id") String id) {
        List<EventEnvelope> events;
        try { events = store.history(id); } catch (IllegalArgumentException invalid) { throw new NotFoundException(); }
        if (events.isEmpty()) throw new NotFoundException();
        List<WorkItemEvent> facts = WorkItemTransitions.facts(events);
        WorkItemEvent item = facts.getLast();
        boolean inProgress = WorkReviewFixLifecycle.inProgress(facts);
        UUID pending = inProgress && waitingForReview(item) && WorkReviewFixPush.holdsItsPush(facts)
                ? WorkReviewFixLifecycle.request(facts).progress().attemptId() : null;
        List<Round> rounds = new ArrayList<>();
        for (WorkReviewFixRows.Batch batch : rows.list(id, item.generation())) {
            Span span = spanOf(facts, item.generation(), batch);
            List<Outstanding> outstanding = outstanding(batch);
            String waiting = batch.id().equals(pending) && !batch.superseded() && "fixing".equals(batch.state())
                    && !outstanding.isEmpty() ? item.progress().execution().head() : null;
            rounds.add(new Round(batch.id().toString(), batch.round(), batch.pullRequest(), batch.reviewedHead(), batch.fixedHead(),
                    batch.state(), batch.reason(), batch.note(), targets(batch), left(batch), batch.stillOpen(), batch.sameModel(),
                    batch.createdAt(), span.lastRun(), span.verification(), batch.targetKind(), batch.superseded(), span.runIds(), outstanding, waiting));
        }
        boolean handed = !inProgress && WorkReviewFixLifecycle.holdsPullRequest(facts);
        List<WorkCheckHandoffs.Check> checks = handed && WorkReviewFixLifecycle.handedOver(item) ? handoffs.find(item) : List.of();
        Handoff handoff = checks.isEmpty() ? null : new Handoff(item.progress().execution().head(),
                checks.stream().map(check -> Outstanding.of(check.number(), check.name(), check.cause())).toList());
        return new View(inProgress, handed,
                WorkReviewFixLifecycle.stoppable(item, facts), WorkReviewFixLifecycle.publishedReview(facts),
                rounds, logNotices.find(id, item.generation()), identity.hasRole("spire-admin") ? pushes.offer(facts) : null,
                item.generation(), events.getLast().sequence(), handoff);
    }

    private static boolean waitingForReview(WorkItemEvent item) {
        if (!"active".equals(item.workflowStatus()) || !"review".equals(item.phase())) return false;
        return switch (item.reason()) {
            case "phase_started", "review_request_pending", "review_result_pending", "review_head_not_observed",
                    "review_in_progress", WorkCheckReruns.RUNNING -> true;
            case null, default -> false;
        };
    }

    private static List<Outstanding> outstanding(WorkReviewFixRows.Batch batch) {
        if (!"checks".equals(batch.targetKind())) return List.of();
        return batch.targets().stream().filter(target -> !WorkReviewFixPrompt.isConflict(target))
                .filter(target -> batch.left().stream().anyMatch(left -> left.number() == target.number()))
                // Unknown includes older rows with no assurance about the stored location.
                .map(target -> Outstanding.of(target.number(), target.cause() == CheckCause.UNKNOWN ? null : target.checkName(),
                        target.cause())).toList();
    }

    /** Keep the legacy target list numeric. The outstanding list supplies safe display names. */
    private static List<WorkReviewFixPrompt.Target> targets(WorkReviewFixRows.Batch batch) {
        if ("findings".equals(batch.targetKind())) return batch.targets();
        return batch.targets().stream().map(target -> WorkReviewFixPrompt.isConflict(target) ? target
                : new WorkReviewFixPrompt.Target(target.number(),
                "check:" + target.number(), "BLOCKER", "Check " + target.number(), "Check failed", null, true)).toList();
    }

    private static List<WorkReviewFixPrompt.Left> left(WorkReviewFixRows.Batch batch) {
        if ("findings".equals(batch.targetKind())) return batch.left();
        return batch.left().stream().map(left -> new WorkReviewFixPrompt.Left(left.number(), batch.targets().stream()
                .anyMatch(target -> target.number() == left.number() && WorkReviewFixPrompt.isConflict(target))
                ? "Conflict unresolved" : "Check unresolved")).toList();
    }

    /** From the batch's request to the event that ends it: a later batch's run or verify never shows on this one. */
    private static Span spanOf(List<WorkItemEvent> facts, long generation, WorkReviewFixRows.Batch batch) {
        // A claim can be sent again for the same run.
        LinkedHashSet<String> runIds = new LinkedHashSet<>();
        String verification = null;
        boolean inside = false;
        for (WorkItemEvent event : facts) {
            if (event.generation() != generation) continue;
            if (WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(event.milestone())) {
                if (inside) break;
                inside = batch.id().equals(event.progress().attemptId());
            } else if (inside && WorkReviewFixLifecycle.ends(event)) break;
            else if (inside && "BUILD_DISPATCH_CLAIMED".equals(event.milestone()) && event.control() != null) runIds.add(event.control().runId());
            else if (inside && "verify".equals(event.phase()) && event.progress().execution() != null
                    && event.progress().execution().verification() != null)
                verification = event.progress().execution().verification().outcome().name();
        }
        return new Span(List.copyOf(runIds), verification);
    }
}
