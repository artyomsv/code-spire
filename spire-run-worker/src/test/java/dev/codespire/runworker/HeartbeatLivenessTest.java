package dev.codespire.runworker;

import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A worker that has not written its lease heartbeat for longer than the limit is not live (artyomsv/code-spire#555),
 * counted from its start until the first heartbeat is written.
 */
class HeartbeatLivenessTest {

    static final Duration LIMIT = Duration.ofMinutes(5);

    static final Duration JUST_PAST = LIMIT.plusSeconds(1);

    static final long STALE_AFTER_SECONDS = 600;

    static final Duration SHUTDOWN_BUDGET = Duration.ofSeconds(45);

    /** The default lease heartbeat. */
    static final Duration HEARTBEAT = Duration.ofSeconds(30);

    private final HeartbeatLiveness liveness = started();

    /** A liveness started at the epoch with the default limit, stale horizon and stop budget. */
    static HeartbeatLiveness started() {
        HeartbeatLiveness bean = unstarted();
        bean.started(null);
        return bean;
    }

    /** The same, before its startup event: its clock at the epoch. */
    static HeartbeatLiveness unstarted() {
        HeartbeatLiveness bean = new HeartbeatLiveness();
        bean.limit = LIMIT;
        bean.staleAfterSeconds = STALE_AFTER_SECONDS;
        bean.shutdownBudget = SHUTDOWN_BUDGET;
        bean.heartbeatEvery = HEARTBEAT;
        bean.clock = at(Duration.ZERO);
        return bean;
    }

    /** A worker that wrote its heartbeats up to now, for as long as the limit. */
    static HeartbeatLiveness steady() {
        HeartbeatLiveness bean = started();
        bean.written();
        bean.clock = at(LIMIT);
        bean.written();
        return bean;
    }

    @Test
    void aWorkerIsSteadyOnceItWroteHeartbeatsForThatLong() {
        assertFalse(liveness.isSteadyFor(Duration.ZERO), "none was written");
        writtenAt(Duration.ZERO);
        writtenAt(LIMIT);

        assertTrue(liveness.isSteadyFor(LIMIT));
        assertFalse(liveness.isSteadyFor(JUST_PAST));
    }

    /** The database was away, or the machine slept. */
    @Test
    void aGapPastTheLimitStartsTheSteadyTimeAgain() {
        writtenAt(Duration.ZERO);
        writtenAt(JUST_PAST);
        assertFalse(liveness.isSteadyFor(HEARTBEAT));

        writtenAt(JUST_PAST.plus(HEARTBEAT));
        assertTrue(liveness.isSteadyFor(HEARTBEAT));
    }

    /** A recovery pass can come before the first heartbeat after the gap. */
    @Test
    void aWorkerIsNotSteadyInAGapPastTheLimit() {
        writtenAt(Duration.ZERO);
        writtenAt(LIMIT);

        liveness.clock = at(LIMIT.plus(JUST_PAST));

        assertFalse(liveness.isSteadyFor(HEARTBEAT));
    }

    /** The first heartbeat after a gap is written while a recovery asks. With one old and one new time it would look steady. */
    @Test
    void aHeartbeatThatComesDuringTheQuestionIsSeenWholeOrNotAtAll() {
        writtenAt(Duration.ZERO);
        writtenAt(LIMIT);
        Duration back = LIMIT.plus(JUST_PAST);
        liveness.clock = new Clock() {
            @Override
            public Instant instant() {
                writtenAt(back);
                return liveness.clock.instant();
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        };

        assertFalse(liveness.isSteadyFor(HEARTBEAT));
        assertTrue(liveness.isSteadyFor(Duration.ZERO), "the heartbeat was written");
    }

    private void writtenAt(Duration sinceStart) {
        liveness.clock = at(sinceStart);
        liveness.written();
    }

    /** A clock stopped this long after the epoch, where {@link #started} starts. */
    static Clock at(Duration sinceStart) {
        return Clock.fixed(Instant.EPOCH.plus(sinceStart), ZoneOffset.UTC);
    }

    private HealthCheckResponse checkAt(Duration sinceStart) {
        liveness.clock = at(sinceStart);
        HeartbeatLivenessCheck check = new HeartbeatLivenessCheck();
        check.heartbeat = liveness;
        return check.call();
    }

    @Test
    void aWorkerIsLiveUpToTheLimitCountedFromItsStart() {
        assertEquals(HealthCheckResponse.Status.UP, checkAt(LIMIT).getStatus());
    }

    @Test
    void aWorkerThatNeverWroteAHeartbeatIsNotLivePastTheLimit() {
        // Counted from the start: with no start recorded the age reads zero and a worker whose database never answered
        // would stay live for ever.
        assertEquals(HealthCheckResponse.Status.DOWN, checkAt(JUST_PAST).getStatus());
    }

    @Test
    void aWrittenHeartbeatStartsTheCountAgain() {
        liveness.clock = at(LIMIT);
        liveness.written();

        assertEquals(HealthCheckResponse.Status.UP, checkAt(LIMIT.plus(LIMIT)).getStatus());
        assertEquals(HealthCheckResponse.Status.DOWN, checkAt(LIMIT.plus(JUST_PAST)).getStatus());
    }

    @Test
    void theStartDoesNotHideAHeartbeatWrittenBeforeIt() {
        HeartbeatLiveness bean = unstarted();
        bean.written();
        bean.clock = at(LIMIT);

        bean.started(null);

        assertEquals(LIMIT, bean.age(), "the start counts only while no heartbeat was written");
    }

    /** The self-check of a cluster comes after it and may take longer than the limit. */
    @Test
    void theEarlyCheckDoesNotStartTheCount() {
        HeartbeatLiveness bean = unstarted();
        bean.check(null);
        bean.clock = at(JUST_PAST);

        bean.started(null);

        assertEquals(Duration.ZERO, bean.age());
    }

    @Test
    void theDownAnswerNamesTheAgeAndTheLimitAndNothingElse() {
        HealthCheckResponse response = checkAt(JUST_PAST);

        Map<String, Object> data = response.getData().orElseThrow();
        assertEquals(Map.of("heartbeatAgeSeconds", JUST_PAST.toSeconds(), "limitSeconds", LIMIT.toSeconds()), data);
        assertEquals(HeartbeatLivenessCheck.NAME, response.getName());
    }

    @Test
    void theCheckIsALivenessCheck() {
        // A readiness check changes nothing for the run worker: nothing routes to it, so nothing would restart it.
        assertTrue(HeartbeatLivenessCheck.class.isAnnotationPresent(Liveness.class));
    }
}
