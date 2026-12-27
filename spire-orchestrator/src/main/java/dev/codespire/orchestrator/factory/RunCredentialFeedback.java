package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * What a run's outcome would say about the key it ran with (FR-F12).
 *
 * <p><b>Two producers, both on a proxied unit.</b> The run worker's model proxy reports what the vendor
 * answered on a model call path, and the run's failure is classified from it:
 * <ul>
 *   <li>{@link RunFailureCause#CREDENTIAL_REJECTED} (a 401): the key is wrong, revoked or out of credit,
 *   an answer that will be the same next time, so the member leaves the pool until an operator replaces
 *   it. A 403 is deliberately not a refusal: it can be a challenge or an entitlement answer.</li>
 *   <li>{@link RunFailureCause#CREDENTIAL_RATE_LIMITED} (a 429): a seat rests until the vendor's own reset,
 *   read from the numbers the proxy reported ({@link SeatLimitReset}), or for the pool's default when they
 *   name none. A key is not rested (operator decision B).</li>
 * </ul>
 * {@code RunResultSagaTest} proves a review run's refusal reaches the pool member its {@code factory_run}
 * row names.
 *
 * <p>An unproxied unit (a seat's only, where {@code spire.run.credential-proxy.mode} or egress leaves it
 * without a model proxy; a run on an API key is refused there) has no producer: a provider refusing its
 * credential surfaces as the harness's own failure ({@code HARNESS_EXIT_NONZERO}, or {@code PROVIDER_ERROR} →
 * {@code MODEL_UNAVAILABLE}), which marks nothing. See
 * {@code techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md}.
 *
 * <p>{@link RunFailureCause#MODEL_UNAVAILABLE} deliberately marks NOTHING, and that restraint is the
 * decision worth recording. It covers a provider outage as well as a rate limit, and the two are
 * indistinguishable in it. Treating it as exhaustion would take a perfectly good key out of rotation
 * for every provider blip.
 *
 * <p>Never throws. This runs after the run's outcome and its charges are already recorded, and a pool
 * bookkeeping fault must not dead-letter a result that has been paid for. That ordering is
 * {@code RunResultSaga}'s and is asserted there, not merely assumed here.
 */
@ApplicationScoped
public class RunCredentialFeedback {

    private static final Logger LOG = Logger.getLogger(RunCredentialFeedback.class);

    @Inject
    FactoryRunProjection projection;

    @Inject
    HarnessCredentialPool pool;

    @Inject
    SeatUsageStore usage;

    @Inject
    SeatRestClaims rests;

    /**
     * Stores what the vendor reported on a run's model answer against the seat the run used. No state is
     * kept here: the stored report is what a later {@code CREDENTIAL_RATE_LIMITED} reads, so a restart
     * between the two messages loses nothing. Never throws.
     */
    public void observed(RunCredentialObserved observed) {
        try {
            Optional<UUID> member = projection.harnessCredentialOf(observed.runId());
            if (member.isEmpty()) {
                LOG.debugf("run %s reported credential numbers but names no pool member", observed.runId());
                return;
            }
            usage.recordUsage(member.orElseThrow(), observed.observedAt(), observed.numbers());
        } catch (RuntimeException e) {
            LOG.errorf(e, "run %s: its credential numbers could not be stored (%s)",
                    observed.runId(), e.getClass().getSimpleName());
        }
    }

    public void reactTo(RunResult result) {
        if (!(result instanceof RunResult.RunFailed failed)) {
            return;
        }
        RunFailureCause cause = RunFailureCause.of(failed.cause());
        if (cause == RunFailureCause.CREDENTIAL_RATE_LIMITED) {
            restLimitedSeat(failed);
            return;
        }
        if (cause != RunFailureCause.CREDENTIAL_REJECTED) {
            return;
        }
        try {
            Optional<UUID> member = projection.harnessCredentialOf(failed.runId());
            if (member.isEmpty()) {
                // Three different situations, and all three must mark nothing: a run dispatched
                // before the pool existed, a run whose dispatch was re-armed (the row nulls the
                // member then, because two commands may be live and only one can be named), and a
                // row that could not be READ -- harnessCredentialOf swallows its SQLException.
                // Marking an arbitrary member for any of them takes a working key out of rotation on
                // no evidence, which is worse than not learning from this run.
                LOG.warnf("run %s reported its harness credential was refused, but no pool member could"
                        + " be attributed to it, so nothing was marked", failed.runId());
                return;
            }
            if (!pool.markRejectedByRun(member.orElseThrow(), failed.runId())) {
                LOG.infof("run %s reported that its credential %s was refused, and nothing was marked: the key was"
                        + " refused already, this run marked it before, or its secret was replaced since", failed.runId(),
                        member.orElseThrow());
            }
        } catch (RuntimeException e) {
            LOG.errorf(e, "run %s: its credential refusal could not be recorded against the pool (%s);"
                    + " the member stays in rotation and the next run will rediscover it",
                    failed.runId(), e.getClass().getSimpleName());
        }
    }

    /**
     * A 429 rests a seat until its vendor's reset, read from the newest report stored for it (this run's
     * or a later one's: either is the seat's current limit). With no believable reset the pool's default
     * rest applies. A key is not rested (operator decision B). Never throws.
     */
    private void restLimitedSeat(RunResult.RunFailed failed) {
        try {
            Optional<UUID> member = projection.harnessCredentialOf(failed.runId());
            if (member.isEmpty()) {
                LOG.warnf("run %s was rate limited, but no pool member could be attributed to it", failed.runId());
                return;
            }
            UUID seat = member.orElseThrow();
            if (!pool.authModeOf(seat).map("SUBSCRIPTION"::equals).orElse(false)) {
                LOG.infof("run %s was rate limited on a key: not rested (operator decision B)", failed.runId());
                return;
            }
            Instant until = usage.usageOf(seat)
                    .map(u -> SeatLimitReset.of(u.numbers(), u.observedAt(), Instant.now()))
                    .orElse(null);
            // Once per run, also across redeliveries and restarts: a replay after the vendor's reset would
            // otherwise start a fresh default rest on a recovered seat (SeatRestClaims).
            rests.restOnce(failed.runId(), seat, until);
        } catch (RuntimeException e) {
            LOG.errorf(e, "run %s: its rate limit could not be recorded against the pool (%s)",
                    failed.runId(), e.getClass().getSimpleName());
        }
    }
}
