package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.CommentSink.ThreadResolution;
import dev.codespire.contract.port.ThreadSource;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.LandThreads;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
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

    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;
    @Inject LandThreads landThreads;
    @Inject WorkLandEffects effects;

    /**
     * Replies on each listed thread that may be resolved, looks again, and resolves it. Each thread stands alone: a
     * refusal leaves that one open, and a fault on it does not stop the others. Safe to repeat: a reply carries the
     * attempt's mark, so a pass after a lost one does not reply twice.
     *
     * @return false when a fault was met that a later pass can get past
     */
    boolean answer(Effect effect, WorkItemEvent item, RepoRef repo) {
        Optional<ScmProvider> reviewer = accounts.resolve(item.repositoryId(), ProviderRole.REVIEWER);
        String bot = reviewer.map(ScmProvider::botAccountId).orElse(null);
        List<Listed> listed = stillListed(effect, item);
        if (listed.isEmpty()) return true;
        if (bot == null || bot.isBlank()) {
            LOG.warnf("Land effect %s resolves no review thread: the reviewer account of %s is not known", effect.id(), repo.full());
            return true;
        }
        try {
            Forge forge = new Forge(clients.threadSource(reviewer.orElseThrow()), clients.reviewerComments(reviewer.orElseThrow()), repo);
            return replyAndResolve(effect, listed, new Reviewer(bot, mark(effect), forge));
        } catch (RuntimeException fault) {
            LOG.warnf("Land effect %s could not answer the review threads of %s#%d (%s)", effect.id(), repo.full(), effect.pullRequest(),
                    WorkLandTarget.cause(fault));
            return definite(fault);
        }
    }

    private record Forge(ThreadSource threads, CommentSink comments, RepoRef repo) {}

    /** Who answers: the bot's stable id, the mark of this attempt's replies, and the forge. */
    private record Reviewer(String id, String mark, Forge forge) {}

    /** Whether every write was answered, a refusal included. */
    private boolean replyAndResolve(Effect effect, List<Listed> listed, Reviewer reviewer) {
        Writes writes = new Writes(effect);
        List<OpenReviewThread> open = openThreads(effect, reviewer);
        List<Listed> replied = new ArrayList<>();
        boolean spoke = false;
        for (Listed thread : listed) {
            OpenReviewThread now = find(open, thread);
            if (now == null || !mayResolve(now, reviewer.id(), reviewer.mark())) continue;
            if (marked(now, reviewer)) { replied.add(thread); continue; }
            if (writes.on(thread, () -> reviewer.forge().comments().replyInThread(reviewer.forge().repo(), effect.pullRequest(),
                    new ThreadRef(thread.ref()), reply(thread, reviewer.mark()))).isPresent()) { replied.add(thread); spoke = true; }
        }
        // A person may have spoken since the first read; the thread is theirs then.
        List<OpenReviewThread> current = spoke ? openThreads(effect, reviewer) : open;
        for (Listed thread : replied) {
            OpenReviewThread now = find(current, thread);
            if (now == null || !mayResolve(now, reviewer.id(), reviewer.mark())) continue;
            Optional<ThreadResolution> done = writes.on(thread, () -> reviewer.forge().comments().resolveThread(reviewer.forge().repo(),
                    effect.pullRequest(), new ThreadRef(thread.ref())));
            if (done.filter(ThreadResolution.RESOLVED_NOW::equals).isPresent()) effects.threadResolved(effect, thread.ref());
        }
        return !writes.faulted;
    }

    private static List<OpenReviewThread> openThreads(Effect effect, Reviewer reviewer) {
        return reviewer.forge().threads().openThreads(reviewer.forge().repo(), effect.pullRequest()).orElse(List.of());
    }

    /** What the approval listed and the review still says does not block; a review that cannot be read now keeps every thread open. */
    private List<Listed> stillListed(Effect effect, WorkItemEvent item) {
        String review = item.progress().execution() == null ? null : item.progress().execution().reviewId();
        List<Listed> now = review == null ? null : landThreads.of(review, effect.approvedHead());
        if (now == null) return List.of();
        Set<String> refs = now.stream().map(Listed::ref).collect(Collectors.toSet());
        return effect.threads().listed().stream().filter(thread -> refs.contains(thread.ref())).toList();
    }

    private static OpenReviewThread find(List<OpenReviewThread> open, Listed listed) {
        return open.stream().filter(thread -> listed.ref().equals(thread.ref())).findFirst().orElse(null);
    }

    /**
     * Whether the thread is the bot's, and the last word in it too. This attempt's own replies do not count as a last
     * word: a person who spoke just before one was not answered by it.
     */
    static boolean mayResolve(OpenReviewThread thread, String bot, String mark) {
        if (!bot.equals(thread.openedBy())) return false;
        List<OpenReviewThread.Comment> spoken = thread.recent();
        for (int last = spoken.size() - 1; last >= 0; last--) {
            OpenReviewThread.Comment comment = spoken.get(last);
            if (!bot.equals(comment.authorId())) return false;
            if (!comment.body().contains(mark)) return true;
        }
        return false;
    }

    private static boolean marked(OpenReviewThread thread, Reviewer reviewer) {
        return thread.recent().stream().anyMatch(comment -> reviewer.id().equals(comment.authorId()) && comment.body().contains(reviewer.mark()));
    }

    private static String mark(Effect effect) {
        return "<!-- land-thread:" + effect.id() + " -->";
    }

    /** Says nothing of the resolve itself: the reply comes first, and the forge may still refuse to resolve the thread. */
    static String reply(Listed thread, String mark) {
        String why = thread.document() ? "It is in a document, and findings in documents do not block approval in this repository."
                : "A " + thread.severity().toLowerCase(Locale.ROOT) + " finding does not block approval in this review round.";
        return why + " The merge of this pull request was approved, and the approval listed this thread as one that may be resolved."
                + " The finding was not declined, and nobody has said that it is fixed.\n\n" + mark;
    }

    /** The writes of one pass, and whether one of them met a fault that a later pass can get past. */
    private static final class Writes {
        private final Effect effect;
        private boolean faulted;

        Writes(Effect effect) { this.effect = effect; }

        /** One write on one thread; empty when it failed, and that thread then stays open. A rate limit ends the pass. */
        <T> Optional<T> on(Listed thread, Supplier<T> write) {
            try { return Optional.of(write.get()); }
            catch (RuntimeException failure) {
                if (failure instanceof ScmApiException api && api.isRateLimited()) throw failure;
                faulted |= !definite(failure);
                LOG.warnf("Land effect %s leaves review thread %s open (%s)", effect.id(), thread.ref(), WorkLandTarget.cause(failure));
                return Optional.empty();
            }
        }
    }

    /**
     * An answer that asking again does not change: a refusal, which GraphQL sends with HTTP 200, or a client error that
     * is neither a timeout nor a rate limit.
     */
    private static boolean definite(RuntimeException failure) {
        return failure instanceof ScmApiException api && !api.isRateLimited()
                && (api.isLastingRefusal() || api.status() >= 400 && api.status() < 500 && api.status() != 408);
    }
}
