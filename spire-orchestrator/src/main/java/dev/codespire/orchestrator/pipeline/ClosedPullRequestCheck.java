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
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Finds the reviews whose close webhook was lost (artyomsv/code-spire#777). A forge does not send a failed delivery
 * again, so such a review stayed open for ever and every restart of it failed on a branch that was gone.
 *
 * <p>Once per hour, each repository's list of open pull requests is read, and a stored open review that is not in it is
 * read alone: only that answer sends the close ({@link FoundPullRequestCloses}). A list that failed or was cut short
 * says nothing, and one repository's failure never stops the others. A forge that cannot list them is left alone. An
 * account that the forge refuses for too many requests is asked nothing more in this check, and other accounts go on.
 *
 * <p>Two orchestrators may do this at once: a close that comes twice changes nothing the second time.
 */
@ApplicationScoped
public class ClosedPullRequestCheck {

    private static final Logger LOG = Logger.getLogger(ClosedPullRequestCheck.class);

    /** Pull requests read alone per account and pass; the next pass goes on after the last of them. */
    static final int READS = 100;
    static final String FOUND = "found by the hourly check";

    @Inject
    PullRequestCloseReads reads;

    @Inject
    RepositoryAccounts accounts;

    @Inject
    ProviderClients clients;

    @Inject
    FoundPullRequestCloses closes;

    /**
     * For each account, the last review it had an answer for, or a failure other than a rate limit: its next check goes
     * on after that one. Each account has its own, so one with a rate limit holds back no other. In memory: after a
     * restart the first check begins at the start of the list again.
     */
    private final Map<UUID, String> cursors = new ConcurrentHashMap<>();

    private record Repository(UUID id, RepoRef repo) {
    }

    /** A stored open review that is not in its repository's list, and the reader that can ask for it. */
    private record Missing(OpenReview review, PullRequestLander reader) {
        String reviewId() {
            return review.reviewId();
        }
    }

    /** One pass: the accounts with a rate limit, and what each account must read alone. */
    private record Pass(Set<UUID> limited, Map<UUID, List<Missing>> missing) {
        void add(UUID account, List<Missing> found) {
            missing.computeIfAbsent(account, ignored -> new ArrayList<>()).addAll(found);
        }
    }

    @Scheduled(every = "${spire.review.closed-check-interval:1h}", delayed = "3m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void check() {
        Map<Repository, List<OpenReview>> stored = reads.openReviews().stream().collect(Collectors.groupingBy(
                review -> new Repository(review.repositoryId(), review.repo()), LinkedHashMap::new, Collectors.toList()));
        Pass pass = new Pass(new HashSet<>(), new LinkedHashMap<>());
        stored.forEach((repository, reviews) -> findMissing(repository, reviews, pass));
        pass.missing().forEach((account, missing) -> readNext(account, missing, pass.limited()));
    }

    private void findMissing(Repository repository, List<OpenReview> stored, Pass pass) {
        UUID asked = null;
        try {
            Optional<ScmProvider> account = accounts.resolve(repository.id(), ProviderRole.REVIEWER);
            if (account.isEmpty() || pass.limited().contains(account.orElseThrow().id())) return;
            asked = account.orElseThrow().id();
            pass.add(asked, notListed(repository, stored, account.orElseThrow()));
        } catch (RuntimeException failure) {
            if (!limitReached(asked, failure, pass.limited())) {
                // The reason only, never the exception: a forge error carries a part of its authenticated response.
                LOG.warnf("repository %s: its open pull requests could not be read (%s); the next check tries again",
                        repository.repo().full(), ChecksReader.reasonOf(failure));
            }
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
                    .map(review -> new Missing(review, reader)).toList();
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
     * Reads at most {@link #READS} with one account, in one order over its repositories, after its cursor and around the
     * end. A rate limit ends it before the cursor moves, so the next check begins with the review that was refused; any
     * other failure is passed over, or a review that always fails would hold the others.
     */
    private void readNext(UUID account, List<Missing> missing, Set<UUID> limited) {
        int read = 0;
        for (Missing one : inOrder(account, missing)) {
            if (read == READS || limited.contains(account)) break;
            readAlone(account, one, limited);
            if (!limited.contains(account)) cursors.put(account, one.reviewId());
            read++;
        }
        if (read < missing.size()) {
            LOG.infof("account %s: %d reviews are not in their lists of open pull requests; %d were read now, the rest in"
                    + " later checks", account, missing.size(), read);
        }
    }

    private List<Missing> inOrder(UUID account, List<Missing> missing) {
        String last = cursors.getOrDefault(account, "");
        return missing.stream().sorted(Comparator
                .comparing((Missing one) -> one.reviewId().compareTo(last) <= 0).thenComparing(Missing::reviewId)).toList();
    }

    private void readAlone(UUID account, Missing missing, Set<UUID> limited) {
        OpenReview review = missing.review();
        try {
            FoundPullRequestCloses.Asked asked = closes.before(review.repositoryId(), review.reviewId());
            Optional<CloseReason> ended = FoundPullRequestCloses.reasonOf(
                    missing.reader().phaseOf(review.repo(), review.prId()));
            if (ended.isPresent()) closes.send(asked, ended.orElseThrow(), FOUND);
        } catch (RuntimeException failure) {
            if (!limitReached(account, failure, limited)) {
                LOG.warnf("review %s: its pull request could not be read, or its close not sent (%s); a later check tries"
                                + " again",
                        review.reviewId(), ChecksReader.reasonOf(failure));
            }
        }
    }
}
