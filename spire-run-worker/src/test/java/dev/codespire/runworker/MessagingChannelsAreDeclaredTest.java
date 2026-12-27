package dev.codespire.runworker;

import io.smallrye.reactive.messaging.annotations.Blocking;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The control channel's separation from the work channel, which nothing else asserts.
 *
 * <p>Every case in {@link RunControlListenerTest} calls {@code onControl} directly, so the listener's
 * behaviour is well covered and its WIRING is not covered at all. A review measured it: repointing
 * {@code @Incoming} at {@code run-commands-in} — the very channel the split exists to escape — left
 * all sixteen of those cases green, while cancel went back to being the no-op the whole task was
 * written to remove. The separation lives entirely in one annotation value and in two blocks of
 * {@code application.yml}, and neither was read by any test.
 *
 * <p>Same shape as {@link ScheduledWorkIsDeclaredTest}, for the same reason: what can be deleted by
 * accident is the declaration, so the declaration is what gets asserted.
 */
class MessagingChannelsAreDeclaredTest {

    private static final String CONTROL_CHANNEL = "run-control-in";

    private static final String WORK_CHANNEL = "run-commands-in";

    private static final String REVIEW_CHANNEL = "review-runs-in";

    @Test
    void controlIsReadFromItsOwnChannelAndNotTheWorkChannel() {
        Incoming incoming = onControl().getAnnotation(Incoming.class);

        assertNotNull(incoming, "without this the listener consumes nothing and cancel is a no-op");
        assertEquals(CONTROL_CHANNEL, incoming.value(),
                "on the work channel a cancel queues behind the run it means to stop, so it is read"
                        + " only once that run has already finished");
    }

    /**
     * The annotation TYPE is the assertion, not merely its presence.
     *
     * <p>{@code io.smallrye.common.annotation.Blocking} carries no {@code ordered} attribute, and
     * Quarkus maps its absence to ordered execution. The class shipped with that one while its own
     * javadoc claimed the opposite, so every control record was processed one at a time: a cancel
     * hung on an unresponsive daemon blocked every later cancel, for every other run — and an
     * unresponsive daemon is exactly when an operator is trying to cancel things.
     */
    @Test
    void controlRecordsAreNotProcessedOneAtATime() {
        Blocking blocking = onControl().getAnnotation(Blocking.class);

        assertNotNull(blocking, "the runtime call must stay off the event loop");
        assertFalse(blocking.ordered(),
                "two cancels for different runs must not wait on each other; a hung one would"
                        + " otherwise hold the channel that every other cancel arrives on");
    }

    @Test
    void verificationsRideTheirOwnTopicNotTheRunResults() {
        String yaml = applicationYaml();
        int channel = yaml.indexOf("run-verifications-out:");
        assertTrue(channel > 0, "a verify result needs its outgoing channel");
        String declared = yaml.substring(channel, yaml.indexOf("serializer: dev.codespire.runworker.RunVerificationSerializer", channel));
        assertTrue(declared.contains("topic: cs.run-verifications"),
                "on cs.run-results the orchestrator would store a verification as the build's terminal result");
    }

    @Test
    void theWorkersSlotsHaveTheirOwnTopic() {
        String yaml = applicationYaml();
        int channel = yaml.indexOf("run-worker-status-out:");
        assertTrue(channel > 0, "without it the orchestrator never hears of this worker");
        assertTrue(yaml.substring(channel, yaml.indexOf("run-verifications-out:", channel)).contains("topic: cs.run-worker-status"));
        assertTrue(yaml.contains("status-interval: 30s"), "the orchestrator forgets a worker after 90 s of silence");
    }

    /** Under a shared group only one worker would get the new keys. */
    @Test
    void everyWorkerReadsTheListOfBuildStores() {
        String yaml = applicationYaml();
        int channel = yaml.indexOf("build-stores-in:");
        assertTrue(channel > 0, "without it a worker never hears of changed keys");
        String declared = yaml.substring(channel, yaml.indexOf("run-commands-in:", channel));
        assertTrue(declared.contains("topic: cs.build-stores"));
        assertTrue(declared.contains("id: spire-run-worker-build-stores-${quarkus.uuid}"));
        assertTrue(declared.contains("failure-strategy: ignore"));
    }

    @Test
    void theTwoChannelsResolveToDifferentTopicsAndDifferentGroups() {
        String yaml = applicationYaml();

        assertTrue(yaml.contains("topic: cs.run-control"), "control needs its own topic");
        assertTrue(yaml.contains("topic: cs.run-commands"), "work keeps its own topic");
        // Distinct group ids, and not by luck: sharing one would make Kafka split the two channels'
        // partitions across the same members.
        assertTrue(yaml.contains("id: spire-run-worker-control-${quarkus.uuid}"),
                "the control group must be PER INSTANCE. A run's handle lives only in the process"
                        + " holding its containers, so a cancel is actionable on exactly one replica"
                        + " -- under a shared group Kafka hands the record to one member, chosen"
                        + " independently of the work topic's assignment, and the cancel lands on a"
                        + " replica that is not running the run and is dropped as a late one");
    }

    @Test
    void theControlChannelDoesNotPrefetch() {
        // A prefetched cancel ages behind the one in hand, because SmallRye stamps a record's age
        // when it is POLLED rather than when its handler starts. RunAckBudget refuses to start
        // without these; this asserts they are actually written, since the budget reads config and
        // config has defaults.
        String control = channelBlock(applicationYaml(), CONTROL_CHANNEL);

        assertTrue(control.contains("records: 1"), "max.poll.records must be 1");
        assertTrue(control.contains("max-queue-size-factor: 1"), "no prefetch queue");
        assertTrue(control.contains("unprocessed-record-max-age"),
                "an explicit threshold, or the channel inherits the 60s default the work channel was"
                        + " raised from after the incident that guard exists to prevent");
    }

    /**
     * The other half. A run holds one of the work channel's slots for its whole duration, so the control lane must
     * share neither the channel nor its pool: a cancel or a permit would wait until a run ends.
     */
    @Test
    void executionHoldsAPoolThatControlNeverWaitsFor() {
        Incoming incoming = onCommand().getAnnotation(Incoming.class);
        Blocking work = onCommand().getAnnotation(Blocking.class);

        assertNotNull(incoming);
        assertEquals(WORK_CHANNEL, incoming.value());
        assertNotNull(work, "a run holds its thread for its whole wall clock");
        assertEquals("build-runs", work.value());
        assertFalse(work.ordered(), "a free slot must not wait for the run before it");
        assertEquals(Blocking.DEFAULT_WORKER_POOL, onControl().getAnnotation(Blocking.class).value(),
                "on the runs' pool a cancel would wait for a free slot");
    }

    /** One slot unless the operator asks for more, and the pool's size is that setting. */
    @Test
    void theBuildPoolIsAsLargeAsTheOperatorSays() {
        assertTrue(applicationYaml().contains("build-concurrency: ${SPIRE_RUN_BUILD_CONCURRENCY:1}"));
        assertTrue(poolBlock("build-runs").contains("max-concurrency: ${spire.run.build-concurrency}"));
    }

    /**
     * The library's own values are 60 s and 5 s. With them a stop would end by the kill, and the runs would never be
     * interrupted while the database is there. StopTime adds these to the shutdown budget.
     */
    @Test
    void bothRunPoolsAreInterruptedBeforeTheWorkerIsKilled() {
        for (String pool : java.util.List.of("review-runs", "build-runs")) {
            assertTrue(poolBlock(pool).contains("shutdown-timeout: 5000"), pool);
            assertTrue(poolBlock(pool).contains("shutdown-check-interval: 1000"), pool);
        }
    }

    /**
     * The review lane (harness reviews, step 4) is a different topic and a different group from the build lane, so a
     * review never waits behind an hour-long build; and it is read like the build lane: one record, no prefetch, a
     * dead-letter queue, and every record still on the topic when a fresh group joins.
     */
    @Test
    void theReviewLaneIsNotTheBuildLane() {
        String yaml = applicationYaml();
        String review = channelBlock(yaml, REVIEW_CHANNEL);
        String work = channelBlock(yaml, WORK_CHANNEL);

        assertTrue(review.contains("topic: cs.review-runs"), review);
        assertTrue(review.contains("id: spire-run-worker-reviews"), review);
        assertFalse(work.contains("cs.review-runs"), "the build lane must not read reviews: " + work);
        assertTrue(review.contains("records: 1"), "max.poll.records must be 1");
        assertTrue(review.contains("max-queue-size-factor: 1"), "no prefetch queue");
        assertTrue(review.contains("unprocessed-record-max-age"), "an explicit threshold, checked by RunAckBudget");
        assertTrue(review.contains("failure-strategy: dead-letter-queue"), review);
        // Earliest (review of PR #367): under latest a command sent before the group's first assignment, or onto a new
        // partition, was skipped for ever while its row stayed queued. The execute claim makes the replay safe.
        assertTrue(review.contains("reset: earliest"), review);
        assertTrue(review.contains("deserializer: dev.codespire.runworker.RunCommandDeserializer"), review);

        Incoming incoming = onReviewCommand().getAnnotation(Incoming.class);
        assertNotNull(incoming, "without this the review lane consumes nothing");
        assertEquals(REVIEW_CHANNEL, incoming.value());
    }

    /**
     * Reviews run side by side on their own named pool, bounded per run-worker instance, so a review does not wait
     * for another review either, up to the cap, and never takes one of the build lane's slots.
     */
    @Test
    void theReviewLaneRunsOnItsOwnBoundedPool() {
        Blocking blocking = onReviewCommand().getAnnotation(Blocking.class);

        assertNotNull(blocking, "a review run holds its thread for the run's whole wall clock");
        assertEquals("review-runs", blocking.value());
        assertFalse(blocking.ordered(), "two reviews must not wait on each other");
        assertTrue(applicationYaml().contains("max-concurrency: ${SPIRE_RUN_REVIEW_CONCURRENCY:2}"),
                "the pool's bound is the operator's setting");
    }

    /** A build that was sent before the group ever saved a place must not be skipped, by this worker or the next one. */
    @Test
    void aFirstCommandOfTheBuildLaneIsNotSkipped() {
        assertTrue(channelBlock(applicationYaml(), WORK_CHANNEL).contains("reset: earliest"));
    }

    /** A question sent while the worker's group was still being assigned must not be skipped. */
    @Test
    void anImageQuestionSentBeforeTheWorkerJoinedIsStillAnswered() {
        assertTrue(channelBlock(applicationYaml(), "harness-image-commands-in").contains("reset: earliest"));
    }

    /** A start lost the same way left the sign-in PENDING for ever (review of PR #168). */
    @Test
    void aSignInStartSentBeforeTheWorkerJoinedIsStillRead() {
        assertTrue(channelBlock(applicationYaml(), "harness-sign-in-commands-in").contains("reset: earliest"));
    }

    /**
     * The sign-in channel once held its record for a whole sign-in on the connector's 60s default; the channel failed
     * and the worker was restarted (2026-12-01). RunAckBudget reads config, and config has defaults, so this asserts
     * the three lines are written.
     */
    @Test
    void theSignInChannelDoesNotPrefetchAndHasAThreshold() {
        String signIn = channelBlock(applicationYaml(), "harness-sign-in-commands-in");

        assertTrue(signIn.contains("records: 1"), "max.poll.records must be 1");
        assertTrue(signIn.contains("max-queue-size-factor: 1"), "no prefetch queue");
        assertTrue(signIn.contains("ms: 300000"), "an explicit five-minute threshold, checked by RunAckBudget");

        Incoming incoming = method(HarnessSignInWorker.class, "onCommand",
                org.eclipse.microprofile.reactive.messaging.Message.class).getAnnotation(Incoming.class);
        assertNotNull(incoming, "without this the sign-in commands are never read");
        assertEquals("harness-sign-in-commands-in", incoming.value());
    }

    private static Method onControl() {
        return method(RunControlListener.class, "onMessage",
                org.eclipse.microprofile.reactive.messaging.Message.class);
    }

    private static Method onCommand() {
        for (Method method : RunDispatcher.class.getMethods()) {
            if (method.isAnnotationPresent(Incoming.class)) {
                return method;
            }
        }
        throw new IllegalStateException("RunDispatcher consumes nothing");
    }

    private static Method onReviewCommand() {
        return method(ReviewRunDispatcher.class, "onCommand", org.eclipse.microprofile.reactive.messaging.Message.class);
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(type.getSimpleName() + "." + name + "() is gone", e);
        }
    }

    /** The shipped config, read as a resource so the test sees what the application will see. */
    private static String applicationYaml() {
        try (InputStream in = RunControlListener.class.getResourceAsStream("/application.yml")) {
            assertNotNull(in, "application.yml is not on the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("application.yml could not be read", e);
        }
    }

    /** A worker pool's key and its values. */
    private static String poolBlock(String pool) {
        String yaml = applicationYaml();
        int start = yaml.indexOf("\n      " + pool + ":");
        assertTrue(start >= 0, pool + " is not declared");
        java.util.regex.Matcher end = java.util.regex.Pattern.compile("\\n {0,6}\\S").matcher(yaml);
        return end.find(start + 1) ? yaml.substring(start, end.start()) : yaml.substring(start);
    }

    /** From a channel's own key to the next one at the same indentation. */
    private static String channelBlock(String yaml, String channel) {
        int start = yaml.indexOf("      " + channel + ":");
        assertTrue(start >= 0, channel + " is not declared");
        int next = yaml.indexOf("\n      ", yaml.indexOf('\n', start + 1));
        while (next >= 0 && yaml.startsWith("\n        ", next)) {
            next = yaml.indexOf("\n      ", next + 1);
        }
        return next < 0 ? yaml.substring(start) : yaml.substring(start, next);
    }
}
