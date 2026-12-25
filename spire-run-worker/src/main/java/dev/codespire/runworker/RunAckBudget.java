package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunRuntime;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.Arrays;

/**
 * Refuses to start when the command channel's settings cannot survive one run.
 *
 * <p>The design says the channel acks on receipt so a run's length never matters to Kafka. That
 * is true of the ack, and it is not the whole story: SmallRye stamps a record's age when it is
 * <b>polled</b>, not when its handler starts, so any record sitting in a prefetch queue behind a
 * running unit ages for that unit's whole wall clock — and the throttled strategy fails the channel
 * when one exceeds {@code throttled.unprocessed-record-max-age.ms}. The review worker learned this
 * live: its consumer died on the first slow call, and the record was redelivered on every restart
 * and killed it again, until a manual offset seek.
 *
 * <p>So three settings hold the design together, and this checks all three rather than trusting
 * the YAML they are written in: no prefetch beyond the record in hand, and a threshold that would
 * still survive a run's full wall clock in the one case the manual ack is late — a claim-store
 * outage, which delays the ack by however long the database takes to answer. The check declares the
 * connector's own defaults, so deleting a line from {@code application.yml} is a refusal to start
 * rather than a silent regression; that is the shape {@code LlmTimeoutBudget} already has.
 */
@ApplicationScoped
public class RunAckBudget {

    /** SmallRye's default; declared here so an absent setting is checked against what applies. */
    static final long DEFAULT_MAX_AGE_MS = 60_000L;

    static final int DEFAULT_POLL_RECORDS = 500;

    static final int DEFAULT_QUEUE_FACTOR = 2;

    /** Head-room over the wall clock for the ack itself to land under a slow claim store. */
    static final Duration ACK_ALLOWANCE = Duration.ofMinutes(5);

    /**
     * The arm in use, asked for its own drain window so the two numbers cannot drift apart
     * silently. Read through the SPI rather than off the Docker class: a core module must not name
     * an arm (the neutrality scan refuses it), and the Kubernetes arm will have a window of its own.
     */
    @Inject
    RunRuntime runtime;

    @Inject
    BuildLane buildLane;

    @ConfigProperty(name = "spire.run.max-wall-clock-seconds")
    long maxWallClockSeconds;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + DEFAULT_MAX_AGE_MS)
    long maxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.max.poll.records",
            defaultValue = "" + DEFAULT_POLL_RECORDS)
    int pollRecords;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.max-queue-size-factor",
            defaultValue = "" + DEFAULT_QUEUE_FACTOR)
    int queueSizeFactor;

    @ConfigProperty(name = "mp.messaging.incoming.run-control-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + DEFAULT_MAX_AGE_MS)
    long controlMaxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.run-control-in.max.poll.records",
            defaultValue = "" + DEFAULT_POLL_RECORDS)
    int controlPollRecords;

    @ConfigProperty(name = "mp.messaging.incoming.run-control-in.max-queue-size-factor",
            defaultValue = "" + DEFAULT_QUEUE_FACTOR)
    int controlQueueSizeFactor;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + DEFAULT_MAX_AGE_MS)
    long reviewMaxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.max.poll.records",
            defaultValue = "" + DEFAULT_POLL_RECORDS)
    int reviewPollRecords;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.max-queue-size-factor",
            defaultValue = "" + DEFAULT_QUEUE_FACTOR)
    int reviewQueueSizeFactor;

    @ConfigProperty(name = "mp.messaging.incoming.harness-sign-in-commands-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + DEFAULT_MAX_AGE_MS)
    long signInMaxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.harness-sign-in-commands-in.max.poll.records",
            defaultValue = "" + DEFAULT_POLL_RECORDS)
    int signInPollRecords;

    @ConfigProperty(name = "mp.messaging.incoming.harness-sign-in-commands-in.max-queue-size-factor",
            defaultValue = "" + DEFAULT_QUEUE_FACTOR)
    int signInQueueSizeFactor;

    /** Before the messaging channels start, so a worker that is refused takes no run from the one that goes on. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        if (buildLane.isOn()) {
            verifyLane(buildBudget(), new LaneSettings(WORK_CHANNEL,
                    Duration.ofMillis(maxAgeMs), pollRecords, queueSizeFactor));
        }
        // The review lane (harness reviews, step 4) under the same rule: a review run holds its pool thread for the
        // run's wall clock, and a record polled while every thread is busy ages behind them.
        verifyLane(reviewBudget(), new LaneSettings(REVIEW_CHANNEL,
                Duration.ofMillis(reviewMaxAgeMs), reviewPollRecords, reviewQueueSizeFactor));
        verifyControl(Duration.ofMillis(controlMaxAgeMs), controlPollRecords, controlQueueSizeFactor);
        if (isHolding() && runtime instanceof PublicationRuntime publication) {
            verifyPublication(permitWindow(publication), Duration.ofMillis(controlMaxAgeMs));
        }
        // The sign-in handler acks on receipt and runs the sign-in on a thread of its own, so its record waits out one
        // hand-off, not a sign-in. It once held the record for the whole sign-in and the 60s default failed the channel
        // (2026-12-01); the control floor keeps a deleted line from bringing that back.
        verifyQuickLane(new LaneSettings(SIGN_IN_CHANNEL, Duration.ofMillis(signInMaxAgeMs), signInPollRecords,
                signInQueueSizeFactor));
    }

    /**
     * The longest that one run may keep its slot, from its claim to its result, or a sign-in may last. A drain must wait that long
     * ({@link DrainTime}). A build may first wait for the checks of the build it starts from. That wait is not in the
     * budgets, whose allowance for the ack covers it.
     */
    Duration longestRun() {
        Duration longest = longer(reviewBudget().whole(), SignInSession.LONGEST);
        if (!buildLane.isOn()) {
            return longest;
        }
        return longer(longest, buildBudget().whole().plus(isHolding() ? HeldBuildUsers.LONGEST_WAIT : Duration.ZERO));
    }

    private static Duration longer(Duration one, Duration other) {
        return one.compareTo(other) < 0 ? other : one;
    }

    /**
     * An arm that refuses every kind of build lane work does so before any unit exists, so no record there waits out a
     * unit's start or salvage: its budget is the Docker one. One kind it runs is enough to need the hold.
     */
    private Budget buildBudget() {
        boolean refusesTheLane = Arrays.stream(LaneWork.values()).allMatch(work -> runtime.refusalOf(work).isPresent());
        Duration hold = refusesTheLane ? Duration.ZERO : runtime.unitHoldWindow();
        return new Budget(Duration.ofSeconds(maxWallClockSeconds), hold.plus(afterTheAgent()), runtime.drainWindow());
    }

    /**
     * The hold is what the arm adds to a run beyond its wall clock: on the cluster arm, the waits for both pods and the
     * init timeout salvage adds to the pod deadline. Zero on Docker.
     */
    private Budget reviewBudget() {
        return new Budget(Duration.ofSeconds(maxWallClockSeconds), runtime.unitHoldWindow(), runtime.drainWindow());
    }

    private boolean isHolding() {
        return runtime instanceof PublicationRuntime && runtime.refusalOf(LaneWork.HELD_BUILD).isEmpty();
    }

    /**
     * What runs after the agent on this lane, and only here: the publisher of a run that pushes, or the gate of a held
     * build, which may be made a second time ({@link PublicationRuntime#gateAgain}), and the upload to a build store.
     */
    private Duration afterTheAgent() {
        if (isHolding() && runtime instanceof PublicationRuntime publication) {
            return runtime.publishWindow().multipliedBy(2).plus(publication.keepWindow());
        }
        return runtime.refusalOf(LaneWork.PUSHING_RUN).isPresent() ? Duration.ZERO : runtime.publishWindow();
    }

    /** A build that has no unit here is published in a time of its own, after the wait for a check that uses it. */
    private static Duration permitWindow(PublicationRuntime arm) {
        return arm.unitOutlivesItsWork() ? arm.publishWindow() : HeldBuildUsers.LIMIT.plus(arm.storedPublishWindow());
    }

    static final String CONTROL_CHANNEL = "run-control-in";

    static final String SIGN_IN_CHANNEL = "harness-sign-in-commands-in";

    static final String WORK_CHANNEL = "run-commands-in";

    static final String REVIEW_CHANNEL = "review-runs-in";

    /** One run-holding lane's three settings, named by its channel so a refusal says which lane it is. */
    record LaneSettings(String channel, Duration maxAge, int pollRecords, int queueSizeFactor) {
    }

    /**
     * How long a run may hold its lane: the wall clock, the arm's {@code hold} ({@link RunRuntime#unitHoldWindow()},
     * the time its create, its salvage and a late publication may take beyond the wall clock) and the publisher's drain.
     */
    record Budget(Duration wallClock, Duration hold, Duration drain) {

        Duration whole() {
            return wallClock.plus(hold).plus(drain);
        }
    }

    /**
     * The control channel needs the same guard for a different reason.
     *
     * <p>It shipped declaring only its topic, group and offset reset, and so inherited the same
     * 60-second default the work channel was explicitly raised from after the incident this class
     * exists to prevent. Its handler is a docker call with no timeout of its own, and the moment an
     * operator most needs to cancel runs is when the daemon is wedged — so the default would fail
     * the channel exactly when cancellation is the thing being relied on.
     *
     * <p>The budget is not the work channel's: a cancel does not wait out a wall clock or a drain,
     * it waits out one unresponsive runtime call. {@link #ACK_ALLOWANCE} is that floor.
     */
    static void verifyControl(Duration maxAge, int pollRecords, int queueSizeFactor) {
        verifyQuickLane(new LaneSettings(CONTROL_CHANNEL, maxAge, pollRecords, queueSizeFactor));
    }

    /**
     * A permit arrives on the control channel, and its handler waits for the publisher it starts. On an arm that runs
     * that publisher in a window of its own the record waits that long, so the channel must let it. Zero on an arm
     * whose publisher has no such window: its budget is the control floor, as before.
     */
    static void verifyPublication(Duration window, Duration controlMaxAge) {
        Duration needed = window.plus(ACK_ALLOWANCE);
        if (!window.isZero() && controlMaxAge.compareTo(needed) < 0) {
            throw new IllegalStateException(CONTROL_CHANNEL + " throttled.unprocessed-record-max-age.ms is "
                    + controlMaxAge.toMillis() + " but a permit's record waits for its publisher, which may take "
                    + window.toSeconds() + "s, plus " + ACK_ALLOWANCE.toSeconds() + "s for the ack to land; the "
                    + "channel would fail during a publication, and every cancel behind it with it.");
        }
    }

    /** The rule for a lane whose handler holds its record for one runtime call or one hand-off, never a run. */
    static void verifyQuickLane(LaneSettings lane) {
        if (lane.pollRecords() != 1 || lane.queueSizeFactor() != 1) {
            throw new IllegalStateException(lane.channel() + " must poll one record with no prefetch "
                    + "(max.poll.records=1, max-queue-size-factor=1); found " + lane.pollRecords() + " and "
                    + lane.queueSizeFactor() + ". A prefetched record ages behind the one in hand, and the "
                    + "connector fails the channel on the record that ages out — which would end every "
                    + "command behind it.");
        }
        if (lane.maxAge().compareTo(ACK_ALLOWANCE) < 0) {
            throw new IllegalStateException(lane.channel() + " throttled.unprocessed-record-max-age.ms is "
                    + lane.maxAge().toMillis() + ", under the " + ACK_ALLOWANCE.toSeconds() + "s a record "
                    + "may need while the runtime or the broker is unresponsive. Below this the channel dies "
                    + "when it is slow, which is when it matters most.");
        }
    }

    /**
     * The rule, separable from CDI so a test can drive it with values that match nothing shipped.
     *
     * @param drain the arm's {@link RunRuntime#drainWindow()}: how long salvage may hold the handler
     *              after the wall clock, which is part of the budget rather than head-room
     */
    static void verify(Duration wallClock, Duration drain, Duration maxAge, int pollRecords, int queueSizeFactor) {
        verifyLane(wallClock, drain, new LaneSettings(WORK_CHANNEL, maxAge, pollRecords, queueSizeFactor));
    }

    /** The rule for any lane whose handler holds its record's turn for a run's wall clock and drain. */
    static void verifyLane(Duration wallClock, Duration drain, LaneSettings lane) {
        verifyLane(new Budget(wallClock, Duration.ZERO, drain), lane);
    }

    /** The same rule on an arm that adds a hold to every run. */
    static void verifyLane(Budget budget, LaneSettings lane) {
        Duration maxAge = lane.maxAge();
        Duration wallClock = budget.wallClock();
        Duration hold = budget.hold();
        Duration drain = budget.drain();
        if (lane.pollRecords() != 1 || lane.queueSizeFactor() != 1) {
            throw new IllegalStateException(lane.channel() + " must poll one record with no prefetch "
                    + "(max.poll.records=1, max-queue-size-factor=1); found " + lane.pollRecords() + " and "
                    + lane.queueSizeFactor() + ". A prefetched record ages behind the running unit for its whole "
                    + "wall clock and fails the channel however promptly the handler acks.");
        }
        // A run holds its slot for the wall clock, then the publisher's drain window, then the
        // allowance for the ack to land, and a record polled while every slot is taken waits that
        // long for the first free one, however many slots there are. The drain is part of the
        // budget: it went from 30s to 300s once and the guard did not notice.
        Duration needed = budget.whole().plus(ACK_ALLOWANCE);
        if (maxAge.compareTo(needed) < 0) {
            throw new IllegalStateException(lane.channel() + " throttled.unprocessed-record-max-age.ms is "
                    + maxAge.toMillis() + " but a run may take " + wallClock.toSeconds() + "s plus "
                    + hold.toSeconds() + "s for the runtime to start and salvage its unit, and to publish or gate it after that, plus the "
                    + "publisher's " + drain.toSeconds() + "s drain plus " + ACK_ALLOWANCE.toSeconds()
                    + "s for the ack to land; the consumer would die on the first run that outlives it "
                    + "and be redelivered to die again on every restart.");
        }
    }
}
