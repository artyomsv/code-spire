package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand.RecordFindingDeclined;
import dev.codespire.contract.event.DomainEvent.FindingDeclined;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Records a declined finding (round-aware re-review, slice 3): the severity and place come from the finding's own row,
 * the aggregate appends {@code FindingDeclined} (never for a BLOCKER, once per thread), and the read models close the
 * finding at once. The projection writes run again on a redelivery, which the aggregate answers with no event: they
 * are idempotent, so a crash between the append and the writes still converges. A BLOCKER changes nothing.
 */
final class DeclineRecorder {

    private static final Logger LOG = Logger.getLogger(DeclineRecorder.class);

    /** The note of a finding a reply withdrew. */
    static final String WITHDRAWN_NOTE = "Withdrawn after a reply.";

    /** What it writes to. */
    record Sinks(ReviewLifecycleService lifecycle, FindingProjection findings, ReviewProjection projection) {
    }

    private final Sinks sinks;

    DeclineRecorder(Sinks sinks) {
        this.sinks = sinks;
    }

    /**
     * {@code verdicts} without those on a thread already declined: a review in flight must not reopen it. The declined
     * threads are those the prior run carries (the newest 50); the projection's merge keeps any declined entry as well.
     */
    List<FindingVerdict> withoutDeclined(String reviewId, List<FindingVerdict> verdicts) {
        if (verdicts.isEmpty()) {
            return verdicts;
        }
        Set<String> declined = sinks.projection().priorRunFor(reviewId).map(PriorRun::decided).orElse(List.of())
                .stream().filter(d -> d.decline() != null && d.threadRef() != null).map(DecidedFinding::threadRef)
                .collect(Collectors.toSet());
        return declined.isEmpty() ? verdicts
                : verdicts.stream().filter(v -> v.threadRef() == null || !declined.contains(v.threadRef())).toList();
    }

    /** Records every ACKNOWLEDGED verdict that names who declined it. */
    void recordVerdicts(String reviewId, List<FindingVerdict> verdicts, int round) {
        for (FindingVerdict verdict : verdicts) {
            if (verdict.status() == FindingVerdict.Status.ACKNOWLEDGED && verdict.decline() != null
                    && verdict.threadRef() != null) {
                record(reviewId, new Seen(verdict.threadRef(), verdict.decline(), verdict.note()), round);
            }
        }
    }

    /** A decline as it was seen: its thread, how and who, and the note it leaves. */
    record Seen(String threadRef, Decline decline, String note) {
    }

    /** Records one decline; a thread with no finding row, or a BLOCKER, records nothing. */
    void record(String reviewId, Seen seen, int round) {
        Optional<FindingProjection.TargetFinding> row = sinks.findings().findByThread(reviewId, seen.threadRef());
        Severity severity = row.map(r -> severityOf(r.severity())).orElse(null);
        if (severity == null || severity == Severity.BLOCKER) {
            LOG.infof("A decline of thread %s on %s is not recorded: %s", seen.threadRef(), reviewId,
                    severity == null ? "no finding row" : "a BLOCKER is never declined");
            return;
        }
        FindingProjection.TargetFinding finding = row.orElseThrow();
        FindingDeclined event = new FindingDeclined(new ThreadRef(seen.threadRef()), finding.path(),
                finding.startLine(), severity, seen.decline().source(), seen.decline().actorId(), round);
        sinks.lifecycle().handle(reviewId, new RecordFindingDeclined(event.threadRef(), event.path(), event.line(),
                event.severity(), event.source(), event.actorId(), round));
        sinks.findings().recordDeclined(reviewId, event);
        sinks.projection().recordDeclined(reviewId, new ReviewProjection.Declined(seen.threadRef(),
                finding.path() + ":" + finding.startLine(), severity, seen.note(), seen.decline()));
    }

    private static Severity severityOf(String stored) {
        try {
            return stored == null || stored.isBlank() ? null : Severity.valueOf(stored);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
