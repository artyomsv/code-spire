package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.factory.RunResultSagaFixture.RecordingProjection;
import jakarta.enterprise.inject.Vetoed;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static dev.codespire.orchestrator.factory.RunResultSagaFixture.REVIEW_CALL;
import static dev.codespire.orchestrator.factory.RunResultSagaFixture.RUN_ID;
import static dev.codespire.orchestrator.factory.RunResultSagaFixture.saga;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A 429 rests a seat until its vendor's reset (seat limits, Task 6); the pool and the run row are fakes. */
class RunCredentialSeatRestTest {

    private static final UUID SEAT = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
    private static final Instant OBSERVED = Instant.now().plus(Duration.ofMinutes(1));

    /**
     * The pool, the usage store and the seat rests in one: every method the feedback reaches is overridden, as a
     * missed one opens a real database. Vetoed: a subclass of a bean is a second bean.
     */
    @Vetoed
    private static final class FakePool extends HarnessCredentialPool {
        String authMode = "SUBSCRIPTION";
        boolean failOnRecord;
        boolean failOnRest;
        final List<Instant> rested = new ArrayList<>();
        int restCalls;
        int recordCalls;
        SeatUsageStore.StoredUsage stored;

        public boolean recordUsage(UUID id, Instant observedAt, Map<String, Double> numbers) {
            recordCalls++;
            if (failOnRecord) {
                throw new IllegalStateException("TEST-pool-fault");
            }
            stored = new SeatUsageStore.StoredUsage(observedAt, numbers);
            return true;
        }

        public Optional<SeatUsageStore.StoredUsage> usageOf(UUID id) {
            return Optional.ofNullable(stored);
        }

        @Override
        public Optional<String> authModeOf(UUID id) {
            return Optional.ofNullable(authMode);
        }

        public boolean markRateLimitedKeepingLonger(UUID id, Instant until) {
            restCalls++;
            if (failOnRest) {
                throw new IllegalStateException("TEST-pool-fault");
            }
            rested.add(until);
            return true;
        }
    }

    private static RecordingProjection projectionNaming(UUID member) {
        RecordingProjection projection = new RecordingProjection() {
            @Override
            public Optional<UUID> harnessCredentialOf(String runId) {
                return Optional.ofNullable(member);
            }
        };
        return projection;
    }

    private static RunCredentialFeedback feedback(RecordingProjection projection, FakePool pool) {
        RunCredentialFeedback feedback = new RunCredentialFeedback();
        feedback.projection = projection;
        feedback.pool = pool;
        // The claim is a database transaction, proven in SeatRestOncePerRunTest; here it hands straight to the fake pool.
        // Named apart from the parameter, so each anonymous store below plainly reaches this one fake.
        FakePool fakePool = pool;
        feedback.usage = new SeatUsageStore() {
            @Override
            public boolean recordUsage(UUID id, Instant observedAt, Map<String, Double> numbers) {
                return fakePool.recordUsage(id, observedAt, numbers);
            }

            @Override
            public Optional<StoredUsage> usageOf(UUID id) {
                return fakePool.usageOf(id);
            }
        };
        feedback.rests = new SeatRestClaims() {
            @Override
            public boolean restOnce(String runId, UUID seat, Instant until) {
                return fakePool.markRateLimitedKeepingLonger(seat, until);
            }
        };
        return feedback;
    }

    private static RunCredentialObserved observation() {
        return new RunCredentialObserved(RUN_ID, OBSERVED, Map.of("retry-after", 60.0));
    }

    private static RunResult.RunFailed limited() {
        return new RunResult.RunFailed(RUN_ID, "CREDENTIAL_RATE_LIMITED", "TEST-429", true, null, List.of());
    }

    @Test
    void aLimitedSeatRestsUntilTheVendorsReset() {
        FakePool pool = new FakePool();
        RunCredentialFeedback feedback = feedback(projectionNaming(SEAT), pool);

        feedback.observed(observation());
        feedback.reactTo(limited());

        assertEquals(List.of(OBSERVED.plusSeconds(60)), pool.rested);
    }

    @Test
    void aLimitWithNoObservationRestsByDefault() {
        FakePool pool = new FakePool();

        feedback(projectionNaming(SEAT), pool).reactTo(limited());

        assertEquals(1, pool.restCalls);
        assertNull(pool.rested.get(0));
    }

    @Test
    void aLimitedKeyIsNotRested() {
        FakePool pool = new FakePool();
        pool.authMode = "API_KEY";

        feedback(projectionNaming(SEAT), pool).reactTo(limited());

        assertEquals(0, pool.restCalls);
    }

    @Test
    void aLimitWithNoMemberMarksNothing() {
        FakePool pool = new FakePool();
        RunCredentialFeedback feedback = feedback(projectionNaming(null), pool);

        feedback.observed(observation());
        feedback.reactTo(limited());

        assertEquals(0, pool.restCalls);
        assertEquals(0, pool.recordCalls);
    }

    @Test
    void anObservationAloneRestsNothing() {
        FakePool pool = new FakePool();

        feedback(projectionNaming(SEAT), pool).observed(observation());

        assertEquals(1, pool.recordCalls);
        assertEquals(0, pool.restCalls);
        assertNotNull(pool.stored);
    }

    @Test
    void aPoolFaultIsSwallowed() {
        FakePool pool = new FakePool();
        pool.failOnRecord = true;

        feedback(projectionNaming(SEAT), pool).observed(observation());

        assertEquals(1, pool.recordCalls);
    }

    @Test
    void aLimitedSeatRestsThroughTheSaga() {
        FakePool pool = new FakePool();
        RecordingProjection projection = projectionNaming(SEAT);
        projection.kind = RunKind.REVIEW;
        projection.binding = REVIEW_CALL;
        RunResultSaga saga = saga(projection);
        saga.credentials = feedback(projection, pool);

        saga.on(observation());
        saga.on(limited());

        assertEquals(List.of(OBSERVED.plusSeconds(60)), pool.rested);
    }

    @Test
    void aFaultWhileRestingIsSwallowed() {
        FakePool pool = new FakePool();
        pool.failOnRest = true;

        feedback(projectionNaming(SEAT), pool).reactTo(limited());

        assertEquals(1, pool.restCalls);
    }

    @Test
    void anUnknownAuthModeRestsNothing() {
        FakePool pool = new FakePool();
        pool.authMode = null;

        feedback(projectionNaming(SEAT), pool).reactTo(limited());

        assertEquals(0, pool.restCalls);
    }
}
