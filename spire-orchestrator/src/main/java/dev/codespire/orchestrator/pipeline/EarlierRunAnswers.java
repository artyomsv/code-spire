package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.CurrentRunHeader;
import dev.codespire.orchestrator.readmodel.EarlierPostThreads;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * A review answer of an earlier run on the same head. A Re-run keeps the commit, so the stale-run guard, which compares
 * commits, lets it through: it would be filed and posted as the new run's answer, and the new run's own answer would
 * follow it. It is charged before this is asked, and it changes nothing else. An answer that names no run (an older
 * worker) keeps the behaviour before the run was on the wire.
 *
 * <p>The check and everything an accepted answer does happen under the review's {@link ReviewRoundLock}, which a forced
 * re-run holds while it starts its round: the re-run is either seen here or starts after the answer's work is done. The
 * step runs on other connections and must not take that lock itself.
 *
 * <p>The current run is the round of the loaded history, as {@link AgentResults} reads it, never the ledger's count: a
 * failed count answers "unknown", and an earlier run's answer would then be taken for the current one's.
 */
@ApplicationScoped
public class EarlierRunAnswers {

    private static final Logger LOG = Logger.getLogger(EarlierRunAnswers.class);

    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject TimelineBroadcaster timeline;
    @Inject CurrentRunHeader header;
    @Inject EarlierPostThreads earlierThreads;

    /** A result that names the round whose command it answers. */
    record Answer(String reviewId, Integer run, String event) {
    }

    /**
     * The round that a step before the review's answer names: a fetched diff, an assembled context, or the failure of a
     * fetch or a model call (artyomsv/code-spire#783). Empty for every other event, and for one of an older worker.
     */
    static Optional<Answer> stepOf(IntegrationEvent event) {
        return Optional.ofNullable(switch (event) {
            case DiffFetched e when e.run() != null -> new Answer(e.reviewId(), e.run(), "DiffFetched");
            case ContextAssembled e when e.run() != null -> new Answer(e.reviewId(), e.run(), "ContextAssembled");
            case ReviewFailed e when e.run() != null && e.runToken() == null ->
                    new Answer(e.reviewId(), e.run(), "ReviewFailed");
            default -> null;
        });
    }

    /** Runs {@code step} under the round lock, unless {@code answer} is an earlier run's. */
    void unlessEarlier(Answer answer, Runnable step) {
        underLock(answer, () -> isEarlier(answer.reviewId(), answer.run()), step);
    }

    /**
     * The same for a post, which names its run by the token: the aggregate guards a completion by the commit only, so an
     * earlier run's late post would complete the current one, and give it its own verdict. Its comments were posted and
     * are kept, each with a finding of its own time. A post with no token (an older worker) is taken as the current run's.
     */
    void unlessEarlier(CommentsPosted posted, Runnable step, Runnable earlier) {
        boolean taken = underLock(new Answer(posted.reviewId(), null, "CommentsPosted"),
                () -> posted.runToken() != null && header.isReplaced(posted.reviewId(), posted.runToken()), step);
        if (!taken) {
            earlier.run();
            earlierThreads.attach(posted, lifecycle.currentState(posted.reviewId()).round());
        }
    }

    /**
     * The same for a post that failed (artyomsv/code-spire#721). An automatic restart reviews the same head, so a refusal
     * delivered again would end the new round and pay for one more. The caller has checked that it names its run.
     */
    void unlessPostEarlier(ReviewFailed failed, Runnable step) {
        underLock(new Answer(failed.reviewId(), null, "ReviewFailed"),
                () -> header.isReplaced(failed.reviewId(), failed.runToken()), step);
    }

    /** Runs {@code step} under the round lock, unless {@code answer} is an earlier run's. */
    void unlessEarlier(ReviewGenerated answer, Runnable step) {
        unlessEarlier(new Answer(answer.reviewId(), answer.run(), "ReviewGenerated"), step);
    }

    /** The same for a verify call's answer. */
    void unlessEarlier(FindingsVerified answer, Runnable step) {
        unlessEarlier(new Answer(answer.reviewId(), answer.run(), "FindingsVerified"), step);
    }

    /** Whether {@code run} is one before the review's current run. Null, a run nobody named, is not. */
    boolean isEarlier(String reviewId, Integer run) {
        return run != null && run < lifecycle.currentState(reviewId).round();
    }

    /**
     * Whether {@code step} ran. A lock that fails to end after it is only logged: the step is stored, and a replay would
     * count it twice.
     */
    private boolean underLock(Answer answer, BooleanSupplier earlier, Runnable step) {
        AtomicBoolean finished = new AtomicBoolean();
        AtomicBoolean taken = new AtomicBoolean();
        try {
            rounds.holding(answer.reviewId(), () -> {
                if (earlier.getAsBoolean()) {
                    timeline.record("result", "dropped:" + answer.event(), answer.reviewId(), "an earlier run's answer");
                } else {
                    step.run();
                    taken.set(true);
                }
                finished.set(true);
                return true;
            });
        } catch (RuntimeException e) {
            if (!finished.get()) throw e;
            LOG.warnf(e, "%s of %s is recorded, but its round lock did not end cleanly", answer.event(), answer.reviewId());
        }
        return taken.get();
    }
}
