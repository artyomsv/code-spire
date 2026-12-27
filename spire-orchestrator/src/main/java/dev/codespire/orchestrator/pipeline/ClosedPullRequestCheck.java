package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.OpenPullRequests;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.OpenReview;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Ends the reviews whose close webhook was lost (artyomsv/code-spire#777). A forge does not send a failed delivery
 * again, so such a review stayed open for ever and every restart of it failed on a branch that was gone.
 *
 * <p>Once per hour, each repository's list of open pull requests is read, and a stored open review that is not in it is
 * read alone: only that answer ends a review, through {@link PullRequestClose#found}. A list that failed or was cut
 * short says nothing, and one repository's failure never stops the others. A forge that cannot list them is left alone.
 * An account that the forge refuses for too many requests is asked nothing more in this check, and other accounts go on.
 *
 * <p>Two orchestrators may do this at once: the second finds the review ended and changes nothing.
 */
@ApplicationScoped
public class ClosedPullRequestCheck {

    private static final Logger LOG = Logger.getLogger(ClosedPullRequestCheck.class);

    /** Pull requests read alone per pass; the next pass goes on after the last of them. */
    static final int READS = 100;
    static final String FOUND = "found by the hourly check";

    @Inject
    PullRequestCloseReads reads;

    @Inject
    RepositoryAccounts accounts;

    @Inject
    ProviderClients clients;

    @Inject
    PullRequestClose closes;

    /**
     * The next check goes on after this review: the one read last, or the one before the first that a rate limit kept
     * from its answer. In memory: after a restart the first check begins at the start of the list again.
     */
    private final AtomicReference<String> cursor = new AtomicReference<>("");

    private record Repository(UUID id, RepoRef repo) {
    }

    /** A stored open review that is not in its repository's list, and the account whose reader can ask for it. */
    private record Missing(OpenReview review, UUID account, PullRequestLander reader) {
        String reviewId() {
            return review.reviewId();
        }
    }

    @Scheduled(every = "${spire.review.closed-check-interval:1h}", delayed = "3m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void check() {
        Map<Repository, List<OpenReview>> stored = reads.openReviews().stream().collect(Collectors.groupingBy(
                review -> new Repository(review.repositoryId(), review.repo()), LinkedHashMap::new, Collectors.toList()));
        Set<UUID> limited = new HashSet<>();
        List<Missing> missing = new ArrayList<>();
        stored.forEach((repository, reviews) -> missing.addAll(missingFrom(repository, reviews, limited)));
        readNext(missing, limited);
    }

    private List<Missing> missingFrom(Repository repository, List<OpenReview> stored, Set<UUID> limited) {
        UUID asked = null;
        try {
            Optional<ScmProvider> account = accounts.resolve(repository.id(), ProviderRole.REVIEWER);
            if (account.isEmpty() || limited.contains(account.orElseThrow().id())) return List.of();
            asked = account.orElseThrow().id();
            return notListed(repository, stored, account.orElseThrow());
        } catch (RuntimeException failure) {
            if (!limitReached(asked, failure, limited)) {
                // The reason only, never the exception: a forge error carries a part of its authenticated response.
                LOG.warnf("repository %s: its open pull requests could not be read (%s); the next check tries again",
                        repository.repo().full(), ChecksReader.reasonOf(failure));
            }
            return List.of();
        }
    }

    private List<Missing> notListed(Repository repository, List<OpenReview> stored, ScmProvider account) {
        PullRequestLander reader = clients.pullRequestReader(account);
        OpenPullRequests open = reader.openPullRequests(repository.repo());
        return switch (open.answer()) {
            case UNSUPPORTED -> List.of();
            case CUT_SHORT -> {
                LOG.warnf("repository %s: it has more open pull requests than one check reads; a lost close of one of"
                        + " its reviews is not found", repository.repo().full());
                yield List.of();
            }
            case COMPLETE -> stored.stream().filter(review -> !open.numbers().contains(review.prId()))
                    .map(review -> new Missing(review, account.id(), reader)).toList();
        };
    }

    /** Keeps the account from more requests in this check, and says so once; false for any other failure. */
    private static boolean limitReached(UUID account, RuntimeException failure, Set<UUID> limited) {
        if (account == null || !ChecksReader.rateLimited(failure)) return false;
        if (limited.add(account)) {
            LOG.warnf("account %s: the forge refuses it for too many requests (%s); this check asks nothing more with it",
                    account, ChecksReader.reasonOf(failure));
        }
        return true;
    }

    /**
     * Reads at most {@link #READS}, in one order over all repositories, after the cursor and around the end. The cursor
     * stops before the first review that a rate limit kept from its answer, so the next check begins with it; any other
     * failure is passed over, or a review that always fails would hold the others.
     */
    private void readNext(List<Missing> missing, Set<UUID> limited) {
        int read = 0;
        boolean kept = false;
        for (Missing one : inOrder(missing)) {
            if (read == READS) break;
            if (!limited.contains(one.account())) {
                read++;
                readAlone(one, limited);
            }
            kept |= limited.contains(one.account());
            if (!kept) cursor.set(one.reviewId());
        }
        if (read < missing.size()) {
            LOG.infof("%d reviews are not in their lists of open pull requests; %d were read now, the rest in later checks",
                    missing.size(), read);
        }
    }

    private List<Missing> inOrder(List<Missing> missing) {
        String last = cursor.get();
        return missing.stream().sorted(Comparator
                .comparing((Missing one) -> one.reviewId().compareTo(last) <= 0).thenComparing(Missing::reviewId)).toList();
    }

    private void readAlone(Missing missing, Set<UUID> limited) {
        OpenReview review = missing.review();
        try {
            PullRequestClose.Seen seen = closes.seen(review.reviewId());
            Optional<CloseReason> ended = PullRequestClose.reasonOf(
                    missing.reader().phaseOf(review.repo(), review.prId()));
            if (ended.isPresent()) closes.found(seen, ended.orElseThrow(), FOUND);
        } catch (RuntimeException failure) {
            if (!limitReached(missing.account(), failure, limited)) {
                LOG.warnf("review %s: its pull request could not be read or closed (%s); a later check tries again",
                        review.reviewId(), ChecksReader.reasonOf(failure));
            }
        }
    }
}
