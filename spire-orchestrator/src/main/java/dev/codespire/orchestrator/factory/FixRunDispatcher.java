package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Turns an accepted {@code /fix} into a dispatched run (FR-F27, ADR-040).
 *
 * <p><b>Its own class rather than more of {@code IntegrationSaga}</b>, which is already past this
 * project's size guideline and has a debt entry saying so. The saga decides whether the command is
 * ADMISSIBLE — who asked, is the review registered, does the thread name an open finding — and this
 * decides whether it is DISPATCHABLE, then does it. The split follows the one {@link FixDispatch}
 * already made: that answers where a fix may push, this assembles and sends the run.
 *
 * <p><b>Every refusal carries a reason, and their ORDER is a decision rather than an accident.</b>
 * An author gets one message, so it should be the one they can act on. What the repository's administrator must set comes
 * first (the switch and the build setup), then the pull request, then the money: what passes by itself is said last.
 *
 * <p><b>A fix runs on the repository's build setup</b> (artyomsv/code-spire#625): its harness, model, thinking level, agent
 * image and payment, through the {@link RunFunding} a build and a review ask. So a seat pays for a fix by the rules it pays for a
 * build: no cap binds it, a resting seat refuses, and no API key is used in its place.
 *
 * <p><b>Nothing is written and nothing is packed before the funding.</b> A run refused before that leaves no row,
 * no claim and no rotation slot consumed — which is why the funding is LAST of the checks: picking a seat or a key
 * stamps {@code last_used_at}, and that is a write. A refusal after the pick has used that turn, and one after the row was
 * written leaves the row: the launch failed, or the factory took the pull request meanwhile ({@link FixDispatch#withdrawn}).
 */
@ApplicationScoped
public class FixRunDispatcher {

    private static final Logger LOG = Logger.getLogger(FixRunDispatcher.class);

    /**
     * A fix names no extra protected paths, and that is not an oversight.
     *
     * <p>The push gate judges the diff against its own floor and is the authority; this list is the
     * per-run ADDITION to it, which the REST endpoint also leaves empty because nothing configures
     * one. Naming paths here would read as the protection and be only a part of it.
     */
    private static final List<String> NO_EXTRA_PROTECTED_PATHS = List.of();

    @Inject
    FixDispatch plans;

    @Inject
    FactoryRunProjection runs;

    @Inject
    dev.codespire.orchestrator.readmodel.ReviewProjection reviews;

    @Inject
    FindingProjection findings;

    @Inject
    MachineAccounts machineAccounts;

    @Inject
    RunCredentials credentials;

    @Inject
    FactoryConfig config;

    /** The switch and what a fix runs with, read together. */
    @Inject
    FixSetups setups;

    @Inject
    RunFunding funding;

    @Inject
    RunLaunch launch;

    /** What became of a {@code /fix} the saga had already accepted. */
    public sealed interface Result permits Dispatched, Refused {
    }

    /** @param runId the address the run answers on, so the durable note can name it */
    public record Dispatched(String runId) implements Result {
    }

    /** Refused, in words the author can act on. */
    public record Refused(String why) implements Result {
    }

    /**
     * @param threadRef the CONVERSATION ROOT, already normalised by the saga — the same value the
     *     finding was looked up by, so both caps count on the key the target was found on
     * @param commentId the comment that typed the command: the idempotency claim, and not optional
     */
    public Result dispatch(String reviewId, RepoRef repo, String threadRef, String commentId,
                           FindingProjection.TargetFinding finding) {
        // FIRST, because it is the only gate that can answer "this already happened" -- and every
        // gate below it is a reason to refuse a NEW request, which a redelivery is not. A repeat
        // delivery told about a spend cap would look like a lost request rather than a finished one.
        Refused duplicate = refuseIfAlreadyBought(reviewId, commentId);
        if (duplicate != null) {
            return duplicate;
        }
        Optional<FixSetup> found = reviews.repositoryIdOf(reviewId).flatMap(setups::find);
        if (found.isEmpty()) {
            return new Refused("This review belongs to no registered repository, so there is no build setup for a fix to run on.");
        }
        FixSetup allowed = found.get();
        if (!allowed.switchedOn()) {
            return new Refused(FixSentences.SWITCHED_OFF);
        }
        UUID repositoryId = allowed.repository().id();
        BuildDefaults.Defaults setup = allowed.build();
        String unusable = FixSentences.setupProblem(setup, config.configuredAgentImages());
        if (unusable != null) {
            return new Refused(unusable);
        }
        // Once: it consults both fix caps and reads the review row, and calling it twice would read
        // a table twice to answer one question.
        FixDispatch.Plan plan = plans.plan(reviewId, threadRef, repo);
        if (plan instanceof FixDispatch.Refused refused) {
            // Its wording, passed through: one source of truth for one refusal.
            return new Refused(refused.why());
        }
        FixDispatch.Planned planned = (FixDispatch.Planned) plan;

        Optional<ScmProvider> account = machineAccounts.resolve(repositoryId);
        if (account.isEmpty()) {
            // MachineAccounts also refuses an account with no login: packing a null login throws inside
            // MachineAccountCredential, which on THIS arm escapes the consumer, so a redelivery and an author told nothing.
            return new Refused(FixSentences.NO_ACCOUNT);
        }
        Optional<FindingProjection.FixSpec> spec = findings.specFor(reviewId, finding.id());
        if (spec.isEmpty() || spec.get().isEmpty()) {
            // The saga already refuses a conversation-origin finding, which is the case users meet.
            // This is the second line: that gate keys on `origin`, so a review-origin row whose text
            // is somehow absent would slip past it and buy a run on a severity and a line number.
            return new Refused("that finding carries no description a fix run could work from");
        }

        // LAST of the checks, because picking a seat or a key is a WRITE: it stamps last_used_at and so consumes a
        // rotation slot. It holds a decrypted secret from here on.
        RunFunding.Choice choice = FixReadiness.choiceOf(setup);
        RunFunding.Funded funded;
        try {
            funded = funding.fund(choice, reviewId);
        } catch (IllegalStateException refusal) {
            return refusedFunding(reviewId, refusal, setup);
        }
        HarnessCredentialPool.PoolMember payer = funded.member();

        RunCommand.ExecuteRun unpaid = new RunCommand.ExecuteRun(planned.runId(), repo,
                FactoryCloneUrls.cloneUrl(planned.scmType(), account.get().baseUrl(), repo),
                planned.baseBranch(), planned.baseCommit(), planned.branch(),
                // The exact image the checked model list was read from, so every worker runs the same one.
                FixPrompt.of(spec.get()), choice.harness(), choice.model(), funded.image(),
                NO_EXTRA_PROTECTED_PATHS, config.wallClockSeconds(),
                credentials.packScm(planned.runId(), account.get().botUsername(), account.get().secret()),
                credentials.packHarness(planned.runId(), funded.handedOver()))
                .onExistingBranch(planned.protectedBranch()).atEffort(choice.effort())
                .withAgentInternet(allowed.internet())
                .paidWith(payer.payer());
        RunCommand.ExecuteRun command = choice.subscription() ? unpaid.paidBySignIn() : unpaid;
        FactoryRunProjection.QueuedRun keyPaid = new FactoryRunProjection.QueuedRun(planned.runId(), choice.harness(),
                choice.model(), planned.baseBranch(), planned.baseCommit(), planned.branch(),
                account.get().botUsername(), payer.id())
                .withCredentialVersion(payer.secretVersion()).asFixFor(reviewId, threadRef, commentId);

        // Recorded BEFORE the launch, so a run can never exist on the bus without a row -- the same
        // ordering the REST endpoint keeps, and the reason RunLaunch may assume the row is there.
        // This write IS the claim: a false answer means the row, and so the claim, is already held.
        if (!runs.queued(choice.subscription() ? keyPaid.paidBySubscription() : keyPaid,
                // Kept for the same reason as a build run's, though a fix run proposes nothing: the
                // runs list shows what each run was asked to do, and a blank there for half the rows
                // would read as "nothing was asked" rather than "this one pushes onto an open one".
                FactoryPullRequestBody.summaryOf(command.prompt()), repositoryId)) {
            return new Refused("a fix run is already recorded at " + planned.runId() + ", so nothing new was dispatched");
        }
        // The factory's review fix may have claimed the pull request since the plan (artyomsv/code-spire#623).
        if (plans.ownedByFactory(reviewId)) return new Refused(plans.withdrawn(runs, planned.runId()));
        LOG.infof("/fix on %s dispatched run %s onto %s", reviewId, planned.runId(), planned.branch());
        return switch (launch.launch(command)) {
            case RunLaunch.Dispatched ignored -> new Dispatched(planned.runId());
            // The row already records which of these two it was, in an operator's words. The author
            // gets the half that differs: whether saying /fix again is safe.
            case RunLaunch.DefiniteMiss ignored -> new Refused("the broker did not accept the run, so nothing was started — ask again once it is reachable");
            case RunLaunch.Uncertain ignored -> new Refused("the run was sent and never acknowledged, "
                    + "so whether it started is unknown — an operator must resolve it, and asking "
                    + "again could start a second one");
        };
    }

    /**
     * Whether this exact comment has already bought a run.
     *
     * <p>A blank comment id is refused rather than treated as "no claim yet", and that direction is
     * the whole point: without a claim a redelivery derives a HIGHER attempt through
     * {@code nextAttempt} — which counts the row the first delivery wrote — so it derives a
     * different run id and passes the {@code ON CONFLICT (run_id)} guard that catches every other
     * duplicate.
     */
    private Refused refuseIfAlreadyBought(String reviewId, String commentId) {
        if (commentId == null || commentId.isBlank()) {
            LOG.warnf("Refusing /fix on %s: the command carried no comment id to claim against", reviewId);
            return new Refused("I could not identify the comment this command came from, "
                    + "so I cannot tell a repeat delivery from a new request — an operator should "
                    + "look at the logs");
        }
        return runs.fixRunFor(reviewId, commentId)
                .map(runId -> new Refused("this comment already started fix run " + runId
                        + ", so nothing new was dispatched"))
                .orElse(null);
    }

    /**
     * A rule says what to do. Anything else is a fault, and it must not read as a missing key: that answer would send an
     * operator to add keys they already have.
     */
    private static Refused refusedFunding(String reviewId, IllegalStateException refusal, BuildDefaults.Defaults setup) {
        return new Refused(FixSentences.of(refusal, setup).orElseGet(() -> {
            LOG.errorf(refusal, "The payment of a fix run on %s could not be chosen", reviewId);
            return "The payment for the fix run could not be chosen, so nothing was started and nothing was spent."
                    + " This is a fault in the deployment, not a missing credential; the log of the orchestrator names it.";
        }));
    }
}
