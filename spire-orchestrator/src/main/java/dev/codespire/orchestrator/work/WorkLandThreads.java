package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.ReviewThreads;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ReviewThreadClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.LandThreads;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Answers and resolves the review threads a land approval listed (artyomsv/code-spire#655), as the REVIEWER account that
 * opened them. The list was fixed when the gate opened; this only takes away from it. A thread is left open when its
 * finding blocks by now, when a person opened it, when a person spoke after the bot, and when who spoke is not known.
 *
 * <p>The account matters: a finding thread resolved by somebody else with push access reads as a decline of the finding
 * at the next review, and the factory account has that access. The bot's own resolve never is one, so the finding stays
 * what it was. Nothing in the review's own rows is changed here.
 */
@ApplicationScoped
public class WorkLandThreads {
    // The land sweep's category: its warnings are read under that name.
    private static final Logger LOG = Logger.getLogger(WorkLandSweep.class);
    /** Opens the mark of every land's reply; the attempt's id ends it. */
    private static final String NOTICE = "<!-- land-thread:";

    /** ANSWERED: nothing is left for a later pass. FAULTED: a later pass can get past it. STOPPED: the threads are not ours now. */
    enum Answer { ANSWERED, FAULTED, STOPPED }

    @Inject RepositoryAccounts accounts;
    @Inject ReviewThreadClients clients;
    @Inject WorkSourceRegistry sources;
    @Inject LandThreads landThreads;
    @Inject WorkLandEffects effects;

    /**
     * Replies on each listed thread that may be resolved, looks at it again, and resolves it. Each thread stands alone: a
     * refusal leaves that one open, and a fault on it does not stop the others. Safe to repeat: a reply carries the
     * attempt's mark, so a pass after a lost one does not reply twice.
     *
     * @param held asked before each write; false ends the pass, because the land was stopped or another pass has it
     */
    Answer answer(Effect effect, WorkItemEvent item, BooleanSupplier held) {
        List<Listed> listed = stillListed(effect, item);
        if (listed.isEmpty()) return Answer.ANSWERED;
        try {
            Reviewer reviewer = reviewer(effect, item);
            return reviewer == null ? Answer.ANSWERED : new Pass(effect, reviewer, held).over(listed);
        } catch (RuntimeException fault) {
            LOG.warnf("Land effect %s could not answer the review threads of pull request #%d (%s)", effect.id(), effect.pullRequest(),
                    WorkLandTarget.cause(fault));
            return isDefinite(fault) ? Answer.ANSWERED : Answer.FAULTED;
        }
    }

    /** Who answers: the bot's stable id, and the threads as its account sees them. */
    private record Reviewer(String id, ReviewThreads threads) {}

    /** Null, and logged, when no account may answer: the threads then stay open. */
    private Reviewer reviewer(Effect effect, WorkItemEvent item) {
        ScmProvider account = accounts.resolve(item.repositoryId(), ProviderRole.REVIEWER).orElse(null);
        if (account == null || account.botAccountId() == null || account.botAccountId().isBlank()) {
            LOG.warnf("Land effect %s resolves no review thread: the reviewer account of its repository is not known", effect.id());
            return null;
        }
        WorkSourceRegistry.Source source = sources.get(item.sourceId())
                .orElseThrow(() -> new IllegalStateException("Work source " + item.sourceId() + " is missing"));
        return clients.of(account, source.repository(), effect.pullRequest())
                .map(threads -> new Reviewer(account.botAccountId(), threads)).orElse(null);
    }

    /** What the approval listed and the review still says does not block; a review that cannot be read now keeps every thread open. */
    private List<Listed> stillListed(Effect effect, WorkItemEvent item) {
        String review = item.progress().execution() == null ? null : item.progress().execution().reviewId();
        List<Listed> now = review == null ? null : landThreads.of(review, effect.approvedHead());
        if (now == null) return List.of();
        Set<String> refs = now.stream().map(Listed::ref).collect(Collectors.toSet());
        return effect.threads().listed().stream().filter(thread -> refs.contains(thread.ref())).toList();
    }

    /** One pass over the listed threads. */
    private final class Pass {
        private final Effect effect;
        private final Reviewer reviewer;
        private final BooleanSupplier held;
        private final String mark;
        private boolean isFaulted;
        private boolean isStopped;

        Pass(Effect effect, Reviewer reviewer, BooleanSupplier held) {
            this.effect = effect;
            this.reviewer = reviewer;
            this.held = held;
            this.mark = NOTICE + effect.id() + " -->";
        }

        Answer over(List<Listed> listed) {
            ReviewThreads.Snapshot seen = reviewer.threads().read();
            for (Listed thread : listed) {
                if (isStopped) break;
                // Resolved by this account since the gate listed it: an earlier pass did it, and its answer was lost.
                if (reviewer.id().equals(seen.resolvedBy().get(thread.ref()))) effects.threadResolved(effect, thread.ref());
                else seen.open().stream().filter(open -> thread.ref().equals(open.ref())).findFirst().ifPresent(open -> attempt(thread, open));
            }
            if (isStopped) return Answer.STOPPED;
            return isFaulted ? Answer.FAULTED : Answer.ANSWERED;
        }

        /** A failure leaves this thread open and goes on with the next one. A rate limit ends the pass. */
        private void attempt(Listed thread, OpenReviewThread open) {
            try { settle(thread, open); }
            catch (RuntimeException failure) {
                if (failure instanceof ScmApiException api && api.isRateLimited()) throw failure;
                isFaulted |= !isDefinite(failure);
                LOG.warnf("Land effect %s leaves review thread %s open (%s)", effect.id(), thread.ref(), WorkLandTarget.cause(failure));
            }
        }

        private void settle(Listed thread, OpenReviewThread open) {
            if (!mayResolve(open, reviewer.id())) return;
            if (!isMarked(open)) {
                if (!isHeld()) return;
                reviewer.threads().reply(open, WorkLandThreads.reply(thread, mark));
            }
            // A person may have spoken since the first read; the thread is theirs then.
            Optional<OpenReviewThread> now = reviewer.threads().again(open).filter(current -> mayResolve(current, reviewer.id()));
            if (now.isEmpty()) return;
            // The approval promised the reason in the thread: without it, deleted or not shown yet, nothing is resolved.
            if (!isMarked(now.orElseThrow())) throw new IllegalStateException("The reply is not in the review thread");
            if (!isHeld()) return;
            reviewer.threads().resolve(now.orElseThrow());
            effects.threadResolved(effect, thread.ref());
        }

        private boolean isHeld() {
            isStopped = !held.getAsBoolean();
            return !isStopped;
        }

        private boolean isMarked(OpenReviewThread thread) {
            return thread.recent().stream().anyMatch(comment -> reviewer.id().equals(comment.authorId()) && comment.body().contains(mark));
        }
    }

    /**
     * Whether the thread is the bot's, and the last word in it too. A land's own replies do not count as a last word,
     * those of an earlier attempt included: they say why a merge goes on, and answer nobody who spoke before them.
     */
    static boolean mayResolve(OpenReviewThread thread, String bot) {
        if (!bot.equals(thread.openedBy())) return false;
        List<OpenReviewThread.Comment> spoken = thread.recent();
        for (int last = spoken.size() - 1; last >= 0; last--) {
            OpenReviewThread.Comment comment = spoken.get(last);
            if (!bot.equals(comment.authorId())) return false;
            if (!comment.body().contains(NOTICE)) return true;
        }
        return false;
    }

    /** Says nothing of the resolve itself: the reply comes first, and the forge may still refuse to resolve the thread. */
    static String reply(Listed thread, String mark) {
        String why = thread.document() ? "It is in a document, and findings in documents do not block approval in this repository."
                : "A " + thread.severity().toLowerCase(Locale.ROOT) + " finding does not block approval in this review round.";
        return why + " The merge of this pull request was approved, and the approval listed this thread as one that may be resolved."
                + " The finding was not declined, and nobody has said that it is fixed.\n\n" + mark;
    }

    /**
     * An answer that asking again does not change: a refusal, which GraphQL sends with HTTP 200, or a client error that
     * is neither a timeout nor a rate limit.
     */
    private static boolean isDefinite(RuntimeException failure) {
        return failure instanceof ScmApiException api && !api.isRateLimited()
                && (api.isLastingRefusal() || api.status() >= 400 && api.status() < 500 && api.status() != 408);
    }
}
