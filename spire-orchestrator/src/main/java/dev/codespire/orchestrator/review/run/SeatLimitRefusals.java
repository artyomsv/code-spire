package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.SeatSentences;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.UUID;

/**
 * Says why a harness review or reply run ended on a seat's usage limit. {@code RunResultSaga} rests the seat in
 * {@code credentials.reactTo} before it hands the result to the review port, so the stored rest is already there when
 * this reads it. A key's rate limit, any other cause and a failed read give no reason: the generic failure stands.
 */
@ApplicationScoped
public class SeatLimitRefusals {

    private static final Logger LOG = Logger.getLogger(SeatLimitRefusals.class);

    @Inject
    FactoryRunProjection runRows;

    @Inject
    HarnessCredentialPool pool;

    /** The sentence naming the seat and its return time; empty unless the run died on a seat's limit. Never throws. */
    public Optional<String> reasonFor(RunResult.RunFailed failed) {
        try {
            if (RunFailureCause.of(failed.cause()) != RunFailureCause.CREDENTIAL_RATE_LIMITED) {
                return Optional.empty();
            }
            Optional<UUID> member = runRows.harnessCredentialOf(failed.runId());
            Optional<String> harness = runRows.harnessOf(failed.runId());
            if (member.isEmpty() || harness.isEmpty()) {
                return Optional.empty();
            }
            return pool.seatRest(member.orElseThrow()).map(rest ->
                    SeatSentences.seatLimited(harness.orElseThrow(), rest.label(), rest.restingUntil()));
        } catch (RuntimeException e) {
            LOG.warnf("run %s: the seat's limit could not be read (%s); the failure stands", failed.runId(),
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
