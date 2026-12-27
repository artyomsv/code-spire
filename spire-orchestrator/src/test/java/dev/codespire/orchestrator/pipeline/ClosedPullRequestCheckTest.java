package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.OpenReview;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The hourly check sends a close only on a complete list and the pull request's own answer (artyomsv/code-spire#777). */
class ClosedPullRequestCheckTest {

    private static final RepoRef FIRST = new RepoRef("TEST-owner", "TEST-first");
    private static final RepoRef SECOND = new RepoRef("TEST-owner", "TEST-second");

    private final FakeCloseReads reads = new FakeCloseReads();
    private final Map<RepoRef, UUID> ids = new HashMap<>();
    private final Set<UUID> withoutAccount = new HashSet<>();
    /** The account of each repository; every repository has its own unless a test shares one. */
    private final Map<UUID, UUID> accounts = new HashMap<>();
    /** The repositories whose lists, and the pull requests whose reads, the forge refuses for too many requests. */
    private final Set<Object> refused = new HashSet<>();
    /** Every list that was asked for. */
    private final List<RepoRef> listed = new ArrayList<>();
    /** Each repository's list; one with none fails its read. */
    private final Map<RepoRef, PullRequestLander.OpenPullRequests> lists = new HashMap<>();
    /** What a pull request read alone answers; one with none fails its read. */
    private final Map<Long, PullRequestLander.PullRequestPhase> phases = new HashMap<>();
    /** What happened, in order: "seen", "read" and "closed". */
    private final List<String> steps = new ArrayList<>();
    private final ClosedPullRequestCheck check = new ClosedPullRequestCheck();

    @BeforeEach
    void wire() {
        check.reads = reads;
        check.accounts = new RepositoryAccounts() {
            @Override
            public Optional<ScmProvider> resolve(UUID repositoryId, ProviderRole role) {
                assertEquals(ProviderRole.REVIEWER, role);
                return withoutAccount.contains(repositoryId) ? Optional.empty()
                        : Optional.of(account(accounts.getOrDefault(repositoryId, repositoryId)));
            }
        };
        check.clients = new ProviderClients() {
            @Override
            public PullRequestLander pullRequestReader(ScmProvider provider) {
                return forge();
            }
        };
        check.closes = new FoundPullRequestCloses() {
            @Override
            public Asked before(UUID repositoryId, String reviewId) {
                steps.add("seen " + reviewId);
                return new Asked(repositoryId, reviewId, 1);
            }

            @Override
            public void send(Asked asked, CloseReason reason, String how) {
                steps.add("closed " + asked.reviewId() + " " + reason + " " + how);
            }
        };
    }

    private static ScmProvider account(UUID id) {
        return new ScmProvider(id, "TEST-bot", "TEST-forge", "https://forge.example.test", "bearer", null,
                "TEST-secret", "900123", true, List.of(), "TEST-bot", null, ProviderRole.REVIEWER);
    }

    private PullRequestLander forge() {
        return new PullRequestLander() {
            @Override
            public OpenPullRequests openPullRequests(RepoRef repo) {
                listed.add(repo);
                if (refused.contains(repo)) throw new TooManyRequests();
                if (!lists.containsKey(repo)) throw new IllegalStateException("TEST-list failed");
                return lists.get(repo);
            }

            @Override
            public PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {
                steps.add("read " + pullRequest);
                if (refused.contains(pullRequest)) throw new TooManyRequests();
                if (!phases.containsKey(pullRequest)) throw new IllegalStateException("TEST-read failed");
                return phases.get(pullRequest);
            }
        };
    }

    private static final class TooManyRequests extends RuntimeException implements ScmApiException {
        @Override
        public int status() {
            return 403;
        }

        @Override
        public boolean isRateLimited() {
            return true;
        }
    }

    private void stored(RepoRef repo, long... numbers) {
        UUID id = ids.computeIfAbsent(repo, ignored -> UUID.randomUUID());
        for (long number : numbers) {
            reads.open.add(new OpenReview(id, reviewId(number), repo, number));
        }
    }

    /** Padded, so the order of the ids is the order of the numbers. */
    private static String reviewId(long number) {
        return "TEST-review-%04d".formatted(number);
    }

    private static PullRequestLander.OpenPullRequests complete(Long... numbers) {
        return PullRequestLander.OpenPullRequests.complete(Set.of(numbers));
    }

    private List<String> closed() {
        return steps.stream().filter(step -> step.startsWith("closed")).toList();
    }

    private List<String> readAlone() {
        return steps.stream().filter(step -> step.startsWith("read")).toList();
    }

    /** What the close compares with is taken before the forge is asked. */
    @Test
    void aReviewMissingFromTheListIsReadAloneAndClosed() {
        stored(FIRST, 1, 2);
        lists.put(FIRST, complete(1L));
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of("seen TEST-review-0002", "read 2",
                "closed TEST-review-0002 MERGED found by the hourly check"), steps);
    }

    @Test
    void aPullRequestClosedWithoutAMergeIsDeclined() {
        stored(FIRST, 2);
        lists.put(FIRST, complete());
        phases.put(2L, PullRequestLander.PullRequestPhase.CLOSED);
        check.check();
        assertEquals(List.of("closed TEST-review-0002 DECLINED found by the hourly check"), closed());
    }

    /** Missing from the list only because it moved between two pages, or an answer nobody can act on. */
    @Test
    void aMissingOneThatIsNotEndedStays() {
        stored(FIRST, 2, 3);
        lists.put(FIRST, complete());
        phases.put(2L, PullRequestLander.PullRequestPhase.OPEN);
        phases.put(3L, PullRequestLander.PullRequestPhase.UNKNOWN);
        check.check();
        assertEquals(List.of("read 2", "read 3"), readAlone());
        assertTrue(closed().isEmpty(), steps.toString());
    }

    @Test
    void aListCutShortReadsAndClosesNothing() {
        stored(FIRST, 2);
        lists.put(FIRST, PullRequestLander.OpenPullRequests.cutShort());
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertTrue(steps.isEmpty(), steps.toString());
    }

    @Test
    void aForgeThatCannotListIsLeftAlone() {
        stored(FIRST, 2);
        lists.put(FIRST, PullRequestLander.OpenPullRequests.unsupported());
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertTrue(steps.isEmpty(), steps.toString());
    }

    @Test
    void aFailedListClosesNothingAndStopsNoOtherRepository() {
        stored(FIRST, 1);
        stored(SECOND, 2);
        lists.put(SECOND, complete());
        phases.put(1L, PullRequestLander.PullRequestPhase.MERGED);
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of("closed TEST-review-0002 MERGED found by the hourly check"), closed());
    }

    @Test
    void aRepositoryWithNoReviewerAccountIsPassedOver() {
        stored(FIRST, 1);
        stored(SECOND, 2);
        withoutAccount.add(ids.get(FIRST));
        lists.put(FIRST, complete());
        lists.put(SECOND, complete());
        phases.put(1L, PullRequestLander.PullRequestPhase.MERGED);
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of("read 2"), readAlone());
    }

    @Test
    void aFailedReadClosesNothingAndStopsNoOtherReview() {
        stored(FIRST, 1, 2);
        lists.put(FIRST, complete());
        phases.put(2L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of("closed TEST-review-0002 MERGED found by the hourly check"), closed());
    }

    /** The first ones stay open for ever here, so a check that always began at the start would never reach the last. */
    @Test
    void oneCheckReadsABoundedNumberAndTheNextGoesOnAfterThem() {
        int total = ClosedPullRequestCheck.READS + 2;
        for (long number = 1; number <= total; number++) {
            stored(FIRST, number);
            phases.put(number, PullRequestLander.PullRequestPhase.OPEN);
        }
        lists.put(FIRST, complete());
        check.check();
        assertEquals(ClosedPullRequestCheck.READS, readAlone().size());
        assertEquals("read 1", readAlone().getFirst());
        steps.clear();
        check.check();
        assertEquals(List.of("read 101", "read 102", "read 1"), readAlone().subList(0, 3));
        assertEquals(ClosedPullRequestCheck.READS, readAlone().size());
    }

    /** A refused list: the account's other repository is not asked, and the other account goes on. */
    @Test
    void aLimitedAccountIsAskedForNoMoreLists() {
        RepoRef third = new RepoRef("TEST-owner", "TEST-third");
        stored(FIRST, 1);
        stored(SECOND, 2);
        stored(third, 3);
        accounts.put(ids.get(SECOND), ids.get(FIRST));
        refused.add(FIRST);
        lists.put(SECOND, complete());
        lists.put(third, complete());
        phases.put(3L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of(FIRST, third), listed);
        assertEquals(List.of("closed TEST-review-0003 MERGED found by the hourly check"), closed());
    }

    /** A refused single read: the rest of that account waits, the other account goes on, and the next check begins there. */
    @Test
    void theNextCheckBeginsWithTheReviewThatALimitKeptBack() {
        stored(FIRST, 1, 2, 4);
        stored(SECOND, 3);
        lists.put(FIRST, complete());
        lists.put(SECOND, complete());
        for (long number = 1; number <= 4; number++) phases.put(number, PullRequestLander.PullRequestPhase.OPEN);
        refused.add(2L);
        check.check();
        assertEquals(List.of("read 1", "read 2", "read 3"), readAlone());
        steps.clear();
        refused.clear();
        check.check();
        assertEquals(List.of("read 2", "read 4", "read 1", "read 3"), readAlone());
    }

    /** Neither a limited account nor one with more failures than a pass reads holds back a third one. */
    @Test
    void eachAccountIsReadOnItsOwn() {
        RepoRef third = new RepoRef("TEST-owner", "TEST-third");
        stored(FIRST, 1);
        refused.add(1L);
        for (long number = 2; number <= ClosedPullRequestCheck.READS + 2; number++) stored(SECOND, number);
        stored(third, 500);
        for (RepoRef repo : List.of(FIRST, SECOND, third)) lists.put(repo, complete());
        phases.put(500L, PullRequestLander.PullRequestPhase.MERGED);
        check.check();
        assertEquals(List.of("closed TEST-review-0500 MERGED found by the hourly check"), closed());
        steps.clear();
        check.check();
        assertTrue(readAlone().contains("read " + (ClosedPullRequestCheck.READS + 2)), "the second account goes on");
    }

    /** The control: any other failure is passed over, or a review that always fails would hold the others. */
    @Test
    void theNextCheckPassesOverAReviewThatFailed() {
        stored(FIRST, 1, 2);
        lists.put(FIRST, complete());
        phases.put(1L, PullRequestLander.PullRequestPhase.OPEN);
        check.check();
        steps.clear();
        check.check();
        assertEquals(List.of("read 1", "read 2"), readAlone());
    }
}
