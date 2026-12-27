package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.OpenPullRequests;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.OpenReview;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /** The review read last. In memory: after a restart the first pass begins at the start of the list again. */
    private final AtomicReference<String> cursor = new AtomicReference<>("");

    private record Repository(UUID id, RepoRef repo) {
    }

    /** A stored open review that is not in its repository's list, and the reader that can ask for it. */
    private record Missing(OpenReview review, PullRequestLander reader) {
        String reviewId() {
            return review.reviewId();
        }
    }

    @Scheduled(every = "${spire.review.closed-check-interval:1h}", delayed = "3m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void check() {
        Map<Repository, List<OpenReview>> stored = reads.openReviews().stream().collect(Collectors.groupingBy(
                review -> new Repository(review.repositoryId(), review.repo()), LinkedHashMap::new, Collectors.toList()));
        List<Missing> missing = new ArrayList<>();
        stored.forEach((repository, reviews) -> missing.addAll(missingFrom(repository, reviews)));
        nextOf(missing).forEach(this::readAlone);
    }

    private List<Missing> missingFrom(Repository repository, List<OpenReview> stored) {
        try {
            Optional<PullRequestLander> account = accounts.resolve(repository.id(), ProviderRole.REVIEWER)
                    .map(clients::pullRequestReader);
            if (account.isEmpty()) return List.of();
            PullRequestLander reader = account.orElseThrow();
            OpenPullRequests open = reader.openPullRequests(repository.repo());
            return switch (open.answer()) {
                case UNSUPPORTED -> List.of();
                case CUT_SHORT -> {
                    LOG.warnf("repository %s: it has more open pull requests than one check reads; a lost close of one of"
                            + " its reviews is not found", repository.repo().full());
                    yield List.of();
                }
                case COMPLETE -> stored.stream().filter(review -> !open.numbers().contains(review.prId()))
                        .map(review -> new Missing(review, reader)).toList();
            };
        } catch (RuntimeException failure) {
            // The reason only, never the exception: a forge error carries a part of its authenticated response.
            LOG.warnf("repository %s: its open pull requests could not be read (%s); the next check tries again",
                    repository.repo().full(), ChecksReader.reasonOf(failure));
            return List.of();
        }
    }

    /** At most {@link #READS}, in one order over all repositories, after the last one read and around the end. */
    private List<Missing> nextOf(List<Missing> missing) {
        String last = cursor.get();
        List<Missing> ordered = missing.stream().sorted(Comparator
                .comparing((Missing one) -> one.reviewId().compareTo(last) <= 0).thenComparing(Missing::reviewId)).toList();
        List<Missing> batch = ordered.subList(0, Math.min(READS, ordered.size()));
        if (!batch.isEmpty()) cursor.set(batch.getLast().reviewId());
        if (batch.size() < ordered.size()) {
            LOG.infof("%d reviews are not in their lists of open pull requests; %d are read now, the rest in the next checks",
                    ordered.size(), batch.size());
        }
        return batch;
    }

    private void readAlone(Missing missing) {
        OpenReview review = missing.review();
        try {
            PullRequestClose.Seen seen = closes.seen(review.reviewId());
            Optional<CloseReason> ended = PullRequestClose.reasonOf(
                    missing.reader().phaseOf(review.repo(), review.prId()));
            if (ended.isPresent()) closes.found(seen, ended.orElseThrow(), FOUND);
        } catch (RuntimeException failure) {
            LOG.warnf("review %s: its pull request could not be read or closed (%s); the next check tries again",
                    review.reviewId(), ChecksReader.reasonOf(failure));
        }
    }
}
