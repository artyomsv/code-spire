package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.ThreadSource;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadMessage;
import dev.codespire.contract.scm.ThreadResolvedBy;
import dev.codespire.contract.scm.ThreadTranscript;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which prior findings a person declined (round-aware re-review, slice 3, spec §5). Two of the three ways are seen
 * here: a thread a person with push access resolved on the forge (decided in code, never sent to the model), and a
 * reconcile {@code acknowledged} backed by such a person's reply in the thread. The third, a reply the bot withdrew,
 * is {@link ReplyDecisions}. A BLOCKER is never declined: its {@code acknowledged} stays open.
 */
final class Declines {

    private static final Logger LOG = Logger.getLogger(Declines.class);

    /** The note of a finding whose thread a person resolved. */
    static final String RESOLVED_NOTE = "Thread resolved by a person with push access.";

    private Declines() {
    }

    /** One {@link ReplyTrust} for a review's threads, so each author is measured once. */
    static ReplyTrust trust(WorkerScmClients.Clients clients, ReconcileSteps.ReviewAt at) {
        return new ReplyTrust(clients.permissions(), at.repo(), clients.botAccountId());
    }

    /** Who resolved each of the pull request's threads; empty when the forge cannot say or the read fails. */
    static Map<String, ThreadResolvedBy> resolvedThreads(CommentSink comments, ReconcileSteps.ReviewAt at) {
        if (!(comments instanceof ThreadSource threads)) {
            return Map.of();
        }
        try {
            return threads.resolvedThreads(at.repo(), at.prId());
        } catch (RuntimeException e) {
            LOG.infof("resolved threads of %s#%d not read (%s): no thread is declined by its resolve",
                    at.repo().full(), at.prId(), e.getClass().getSimpleName());
            return Map.of();
        }
    }

    /**
     * An ACKNOWLEDGED verdict with a {@code THREAD_RESOLVED} decline for each prior finding whose thread a person with
     * push access resolved, a BLOCKER excepted.
     */
    static List<FindingVerdict> resolved(List<PriorFinding> prior, Map<String, ThreadResolvedBy> resolved,
                                         ReplyTrust trust) {
        List<FindingVerdict> declined = new ArrayList<>();
        for (PriorFinding finding : prior) {
            ThreadResolvedBy by = finding.threadRef() == null ? null : resolved.get(finding.threadRef());
            if (by == null || finding.severity() == Severity.BLOCKER || !trust.mayDecide(by.actorId())) {
                continue;
            }
            declined.add(new FindingVerdict(finding.threadRef(), finding.path(), finding.line(),
                    FindingVerdict.Status.ACKNOWLEDGED, RESOLVED_NOTE,
                    new Decline(Decline.Source.THREAD_RESOLVED, by.actorId(), by.handle())));
        }
        return declined;
    }

    /** The prior findings no {@link #resolved} verdict closed: what the model still judges. */
    static List<PriorFinding> unresolved(List<PriorFinding> prior, List<FindingVerdict> resolved) {
        Set<String> closed = threads(resolved);
        return prior.stream().filter(f -> f.threadRef() == null || !closed.contains(f.threadRef())).toList();
    }

    /**
     * The model's verdicts with each ACKNOWLEDGED one decided: on a BLOCKER, or with no reply in its thread from a
     * person who may decide, it is STILL_OPEN (its note kept); otherwise it names that person as a {@code RECONCILE}
     * decline. {@code transcripts} are already {@link ReplyTrust#filtered}. A verdict with a decline is kept.
     */
    static List<FindingVerdict> backed(List<FindingVerdict> verdicts, List<PriorFinding> prior,
                                       Map<String, ThreadTranscript> transcripts, ReplyTrust trust) {
        Map<String, Severity> severities = new HashMap<>();
        prior.stream().filter(f -> f.threadRef() != null).forEach(f -> severities.put(f.threadRef(), f.severity()));
        return verdicts.stream().map(v -> backed(v, severities.get(v.threadRef()), transcripts, trust)).toList();
    }

    private static FindingVerdict backed(FindingVerdict verdict, Severity severity,
                                         Map<String, ThreadTranscript> transcripts, ReplyTrust trust) {
        if (verdict.status() != FindingVerdict.Status.ACKNOWLEDGED || verdict.decline() != null) {
            return verdict;
        }
        ThreadMessage reply = verdict.threadRef() == null ? null
                : lastTrustedReply(transcripts.get(verdict.threadRef()), trust);
        if (severity == Severity.BLOCKER || reply == null) {
            return new FindingVerdict(verdict.threadRef(), verdict.path(), verdict.line(),
                    FindingVerdict.Status.STILL_OPEN, verdict.note());
        }
        return verdict.withDecline(new Decline(Decline.Source.RECONCILE, reply.authorId(), reply.author()));
    }

    /** The last reply in the thread written by a person who may decide; null when there is none. */
    static ThreadMessage lastTrustedReply(ThreadTranscript transcript, ReplyTrust trust) {
        if (transcript == null || transcript.messages() == null) {
            return null;
        }
        ThreadMessage last = null;
        for (ThreadMessage message : transcript.messages()) {
            if (!message.fromBot() && trust.mayDecide(message.authorId())) {
                last = message;
            }
        }
        return last;
    }

    /** {@code judged} with each thread a {@link #resolved} verdict closed replaced by that verdict. */
    static List<FindingVerdict> merged(List<FindingVerdict> judged, List<FindingVerdict> resolved) {
        Set<String> closed = threads(resolved);
        List<FindingVerdict> out = new ArrayList<>(judged.stream()
                .filter(v -> v.threadRef() == null || !closed.contains(v.threadRef())).toList());
        out.addAll(resolved);
        return out;
    }

    /**
     * A harness finish: the agent judged every prior finding, so a thread a person resolved overrides its verdict and
     * each ACKNOWLEDGED one is {@link #backed} by the thread read again now (the prepare does not keep it).
     */
    static List<FindingVerdict> atFinish(List<FindingVerdict> judged, List<PriorFinding> prior,
                                         WorkerScmClients.Clients clients, ReconcileSteps.ReviewAt at) {
        ReplyTrust trust = trust(clients, at);
        List<FindingVerdict> resolved = resolved(prior, resolvedThreads(clients.comments(), at), trust);
        Set<String> acknowledged = judged.stream().filter(v -> v.status() == FindingVerdict.Status.ACKNOWLEDGED)
                .map(FindingVerdict::threadRef).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        List<PriorFinding> toRead = prior.stream()
                .filter(f -> f.threadRef() != null && acknowledged.contains(f.threadRef())).toList();
        Map<String, ThreadTranscript> transcripts = ReconcileSteps.transcripts(clients, at, toRead, trust);
        return merged(backed(judged, prior, transcripts, trust), resolved);
    }

    private static Set<String> threads(List<FindingVerdict> verdicts) {
        return verdicts.stream().map(FindingVerdict::threadRef).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
    }
}
