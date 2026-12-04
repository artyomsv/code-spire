package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.CodeReferences;
import dev.codespire.contract.review.LinkSource;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.caps.CapPolicy;
import dev.codespire.orchestrator.context.WorkerContextCredentials;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harness reviews, step 8 (operator ruling 2026-11-13): a fork author writes the title, branch and description the
 * links are read from, so an untrusted pull request gathers none of those links, on the API path and the harness path
 * alike, unless a worker reports a trusted author for them (step 8b, ContextLinksTrustTest). The PR text, the target
 * branch's rules and the code references are kept.
 *
 * <p>Wired as {@code DiffSizeGateTest} is: hand-built fakes, no container. Every fake overrides each method the
 * DiffFetched path reaches (CLAUDE.md, saga test fakes).
 */
class ResultSagaUntrustedLinksTest {

    private static final List<dev.codespire.contract.review.RuleFile> RULE_FILES = List.of(
            dev.codespire.contract.review.RuleFile.of(".codespire", "TEST-RULES"),
            dev.codespire.contract.review.RuleFile.of(".codespire.d/java.md", "TEST java rules"));

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    private static final String COMMIT = "abc123";
    private static final Set<String> LINKS = Set.of("TEST-1", "https://example.invalid/TEST-page");
    private static final CodeReferences CODE = new CodeReferences(Set.of("src/TEST.java"), Set.of("TESTSymbol"));

    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final List<String> targetReads = new ArrayList<>();

    /** The row the fake target read answers with; null is a review whose row cannot be read. */
    private FixTargets.PushTarget fixedTarget;

    /** What the fake trust answers per author id (step 8b). */
    private Map<String, LinkAuthorTrust.Verdict> verdicts = Map.of();

    @Test
    void aForkGathersNoLinks() {
        sagaForTarget(target(true)).on(diffFetched(LINKS));

        assertTrue(gather().references().isEmpty(), gather().references().toString());
        assertTrue(events.contains("context links skipped: untrusted pull request"), events.toString());
    }

    @Test
    void anUnknownForkStatusGathersNoLinks() {
        sagaForTarget(target(null)).on(diffFetched(LINKS));

        assertTrue(gather().references().isEmpty(), gather().references().toString());
        assertTrue(events.contains("context links skipped: untrusted pull request"), events.toString());
    }

    @Test
    void aSameRepositoryPullRequestKeepsItsLinks() {
        sagaForTarget(target(false)).on(diffFetched(LINKS));

        assertEquals(LINKS, gather().references());
        assertTrue(events.stream().noneMatch(line -> line.contains("links skipped")), events.toString());
    }

    @Test
    void aForkKeepsItsRulesAndCodeReferences() {
        sagaForTarget(target(true)).on(diffFetched(LINKS));

        assertEquals("TEST-RULES", gather().repoRules());
        assertEquals(RULE_FILES, gather().ruleFiles(), "the target branch's rule files reach a fork review too");
        assertEquals(CODE, gather().codeReferences());
        assertEquals(7L, gather().prId());
    }

    /** The CI state read at diff-fetch reaches the context gather unchanged (review quality increment 6a). */
    @Test
    void theCiContextReachesTheGather() {
        List<dev.codespire.contract.review.ContextItem> ci = List.of(new dev.codespire.contract.review.ContextItem(
                dev.codespire.contract.review.ContextItem.CI_CHECKS, "Checks on commit abc123", "- TEST-build: failure",
                null));

        sagaForTarget(target(false)).on(diffFetched(LINKS).withCiContext(ci));

        assertEquals(ci, gather().ciContext());
        assertEquals(RULE_FILES, gather().ruleFiles());
    }

    /** The diff size is kept for the commit it was measured at, for the harness run's wall clock (6c). */
    @Test
    void theDiffSizeIsKeptForItsCommit() {
        sagaForTarget(target(false)).on(diffFetched(LINKS));

        assertTrue(events.contains("diff size " + COMMIT + " 10 false"), events.toString());
    }

    /** A review whose row cannot be read has unknown provenance, which is untrusted. */
    @Test
    void aReviewWithNoRowGathersNoLinks() {
        sagaWithoutTarget().on(diffFetched(LINKS));

        assertTrue(gather().references().isEmpty(), gather().references().toString());
    }

    /** With no link there is nothing to cut, so nothing is read and nothing is said. */
    @Test
    void aPullRequestWithNoLinksReadsNoRowAndSaysNothing() {
        sagaForTarget(target(true)).on(diffFetched(Set.of()));

        assertTrue(gather().references().isEmpty());
        assertTrue(targetReads.isEmpty(), targetReads.toString());
        assertTrue(events.stream().noneMatch(line -> line.contains("links skipped")), events.toString());
    }

    /**
     * Step 8b, end to end through the saga: a fork keeps the links of a comment by someone with push access and drops
     * the fork author's own, and the GatherContext carries only the kept ones.
     */
    @Test
    void aForkGathersOnlyATrustedCommentsLinks() {
        verdicts = Map.of("TEST-101", new LinkAuthorTrust.Verdict(true, "CAN_PUSH"),
                "TEST-7", new LinkAuthorTrust.Verdict(false, "CANNOT_PUSH"));
        DiffFetched event = diffFetched(LINKS).withLinkSources(List.of(
                new LinkSource(LinkSource.Kind.PULL_REQUEST, "TEST-7", "TEST-forker", LINKS),
                new LinkSource(LinkSource.Kind.COMMENT, "TEST-101", "TEST-maintainer", Set.of("TEST-9"))));

        sagaForTarget(target(true)).on(event);

        assertEquals(Set.of("TEST-9"), gather().references());
        assertTrue(events.stream().anyMatch(line -> line.startsWith("context links kept from trusted authors")
                && line.contains("@TEST-maintainer") && line.contains("@TEST-forker (CANNOT_PUSH)")), events.toString());
    }

    private ActionCommand.GatherContext gather() {
        assertEquals(1, emitted.size(), "one GatherContext is emitted: " + emitted);
        return assertInstanceOf(ActionCommand.GatherContext.class, emitted.getFirst());
    }

    private static DiffFetched diffFetched(Set<String> references) {
        return new DiffFetched(REVIEW_ID, 7L, COMMIT, 1, List.of("java"), 10, false, references, "TEST-RULES", CODE)
                .withRuleFiles(RULE_FILES);
    }

    private static FixTargets.PushTarget target(Boolean fromFork) {
        return new FixTargets.PushTarget("github", REPO.workspace(), REPO.slug(), 7L, "TEST-source", "TEST-main",
                COMMIT, "OPEN", fromFork);
    }

    private ResultSaga sagaForTarget(FixTargets.PushTarget target) {
        fixedTarget = target;
        return saga();
    }

    private ResultSaga sagaWithoutTarget() {
        fixedTarget = null;
        return saga();
    }

    private ResultSaga saga() {
        ResultSaga saga = new ResultSaga();
        saga.timeline = timeline();
        saga.lifecycle = lifecycle();
        saga.projection = projection();
        saga.commands = commands();
        saga.workerContextCredentials = credentials();
        saga.providers = providers();
        saga.capPolicy = capPolicy();
        saga.contextLinks = contextLinks();
        return saga;
    }

    private TimelineBroadcaster timeline() {
        return new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
    }

    private ReviewLifecycleService lifecycle() {
        return new ReviewLifecycleService() {
            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 7L, ReviewState.Status.REVIEWING,
                        COMMIT, Set.of(), null, Map.of(), Set.of());
            }
        };
    }

    private ReviewProjection projection() {
        return new ReviewProjection() {
            /** The diff size the harness launch reads (6c). */
            @Override
            public void setDiffSize(String reviewId, String commit, long bytes, boolean truncated) {
                events.add("diff size " + commit + " " + bytes + " " + truncated);
            }
            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                events.add(detail);
            }

            @Override
            public void updateStage(String reviewId, int stage) {
            }
        };
    }

    private CommandsEmitter commands() {
        return new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
    }

    private WorkerContextCredentials credentials() {
        return new WorkerContextCredentials() {
            @Override
            public Optional<String> packAll(String workspace) {
                return Optional.empty();
            }
        };
    }

    private ReviewProviderResolver providers() {
        return new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return Optional.empty();
            }
        };
    }

    private CapPolicy capPolicy() {
        return new CapPolicy() {
            @Override
            public OptionalInt maxChangedFiles() {
                return OptionalInt.empty();
            }

            @Override
            public OptionalLong maxDiffBytes() {
                return OptionalLong.empty();
            }
        };
    }

    private ContextLinks contextLinks() {
        ContextLinks links = new ContextLinks();
        links.targets = targets();
        links.projection = projection();
        links.trust = new LinkAuthorTrust() {
            @Override
            public Map<String, Verdict> decide(String reviewId, List<LinkSource> sources) {
                return verdicts;
            }
        };
        return links;
    }

    private FixTargets targets() {
        return new FixTargets() {
            @Override
            public Optional<PushTarget> forReview(String reviewId) {
                targetReads.add(reviewId);
                return Optional.ofNullable(fixedTarget);
            }
        };
    }
}
