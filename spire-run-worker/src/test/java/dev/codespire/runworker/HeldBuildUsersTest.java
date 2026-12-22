package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** One user of a held build at a time, decided by a real database: checks, builds that continue, and publications. */
@QuarkusTest
class HeldBuildUsersTest {
    private static final String COULD_NOT_RUN = "verify_could_not_run";

    @Inject
    WorkRunStore runs;

    @Inject
    WorkVerifyStore verifies;

    @Inject
    RunClaimStore claims;

    @Inject
    WorkspaceLeases leases;

    @Inject
    DataSource dataSource;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    /** Shorter than the real limit, for the cases in which a check never ends. */
    private Duration limit = HeldBuildUsers.LIMIT;
    private HeldBuildUsers users;
    private HeldBuildFixture fixture;

    @BeforeEach
    void wire() {
        users = new HeldBuildUsers() {
            @Override boolean endChecks(String heldRunId, Duration asked) {
                return super.endChecks(heldRunId, asked.compareTo(limit) < 0 ? asked : limit);
            }

            @Override boolean end(String heldRunId, List<UUID> attempts, Duration asked) {
                return super.end(heldRunId, attempts, asked.compareTo(limit) < 0 ? asked : limit);
            }
        };
        users.dataSource = dataSource;
        users.pause = Duration.ofMillis(20);
        fixture = new HeldBuildFixture(runs, verifies, users);
        users.runtime = fixture.runtime;
        fixture.builds.claims = claims;
        fixture.builds.leases = leases;
    }

    @AfterEach
    void deleteExactFixtures() throws Exception {
        fixture.beforeTheFirstObject.countDown();
        fixture.runtime.removalFails = false;
        until(() -> {
            // A check that a failed test left behind may still be about to start.
            List.copyOf(fixture.runtime.live.keySet()).forEach(id -> fixture.runtime.removeVerify(null, id));
            threads.shutdown();
            return threads.isTerminated();
        });
        try (Connection c = dataSource.getConnection()) {
            for (String id : fixture.ids) {
                for (String table : List.of("work_verify", "work_run", "run_claim", "run_lease")) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM runworker." + table + " WHERE run_id=?")) {
                        ps.setString(1, id);
                        ps.executeUpdate();
                    }
                }
                LiveSecrets.forget(id);
                LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS);
            }
        }
    }

    private static void until(BooleanSupplier happened) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!happened.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "TEST waited 30 s for something that never happened");
            Thread.sleep(20);
        }
    }

    private Future<?> startsChecking(RunCommand.VerifyWork check) throws InterruptedException {
        Future<?> running = threads.submit(() -> fixture.check(check));
        until(() -> fixture.runtime.live.containsKey(check.attemptId()));
        return running;
    }

    private RunResult.RunFailed failureOf(RunCommand.ExecuteWorkRun build) {
        return assertInstanceOf(RunResult.RunFailed.class, runs.find(build.runId()).orElseThrow().terminal());
    }

    @Test
    void aRetryEndsTheCheckOfTheBuildItStartsFromFirst() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(check);

        fixture.build(fixture.retryOf(held));

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "launched with 0 checks", "destroyed with 0 checks"),
                fixture.events);
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(check));
        assertFalse(fixture.checks.registry.isExecuting(held.runId()));
    }

    /** Its row is committed and it has made nothing, so a retry that looked for objects only would see none and start. */
    @Test
    void aRetryWaitsForACheckThatHasClaimedAndMadeNothingYet() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.beforeTheFirstObject = new CountDownLatch(1);
        Future<?> checking = threads.submit(() -> fixture.check(check));
        HeldBuildFixture.await(fixture.checkClaimed);
        Future<?> retrying = threads.submit(() -> fixture.build(fixture.retryOf(held)));
        until(() -> fixture.runtime.removals.size() > 1);
        assertEquals(List.of(), fixture.events, "the retry must not start while the check may still make a pod");

        fixture.beforeTheFirstObject.countDown();

        retrying.get(30, TimeUnit.SECONDS);
        checking.get(30, TimeUnit.SECONDS);
        assertEquals("launched with 0 checks", fixture.events.get(2), fixture.events.toString());
    }

    @Test
    void aLateCheckIsRefusedWhileARetryRuns() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.claim(fixture.retryOf(held));
        RunCommand.VerifyWork late = HeldBuildFixture.checkOf(held);

        fixture.check(late);

        assertEquals(COULD_NOT_RUN, fixture.reasonOf(late));
        assertEquals(List.of(), fixture.events);
        assertEquals(List.of(), fixture.runtime.removals, "a refused check does not call the runtime");
    }

    /** The retry's row says ready before the build it replaces is retired: in between, both rows are ready. */
    @Test
    void aLateCheckIsRefusedOnceTheRetryIsReadyAndARedeliveryStartsNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        runs.claim(retry);
        fixture.becomesReady(retry);
        RunCommand.VerifyWork late = HeldBuildFixture.checkOf(held);

        fixture.check(late);
        fixture.check(late);

        assertEquals("ready", runs.find(held.runId()).orElseThrow().state(), "the case this test is for");
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(late));
        assertEquals(List.of(), fixture.events);
        assertEquals(WorkVerifyStore.Answer.REDELIVERED, verifies.claim(late).answer());
    }

    /** A retry that failed left the build it started from as it was, so that build may be checked again. */
    @Test
    void aBuildWhoseRetryFailedMayBeCheckedAgain() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        runs.claim(retry);
        runs.terminal(new RunResult.RunFailed(retry.runId(), "WORKER_FAILED", "TEST failed", false, null, List.of()));

        assertEquals(WorkVerifyStore.Answer.CLAIMED, verifies.claim(HeldBuildFixture.checkOf(held)).answer());
    }

    @Test
    void aCheckOfABuildThatIsPublishedOrRetiredCouldNotRun() {
        RunCommand.ExecuteWorkRun published = fixture.waiting();
        assertTrue(runs.claimPublication(HeldBuildFixture.permitOf(published)));
        RunCommand.ExecuteWorkRun retired = fixture.waiting();
        assertTrue(runs.retire(retired.runId(),
                new RunResult.RunFailed(retired.runId(), "CANCELLED", "TEST superseded", false, null, List.of())));

        for (RunCommand.ExecuteWorkRun held : List.of(published, retired)) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
            fixture.check(check);
            assertEquals(COULD_NOT_RUN, fixture.reasonOf(check));
        }
        assertEquals(List.of(), fixture.events);
    }

    @Test
    void aCheckOfABuildThisDatabaseDoesNotKnowIsStillCheckpointMissing() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.command());

        fixture.check(check);

        assertEquals("checkpoint_missing", fixture.reasonOf(check));
    }

    @Test
    void aNewCheckEndsAnOlderCheckOfTheSameBuildFirst() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork older = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(older);
        RunCommand.VerifyWork newer = HeldBuildFixture.checkOf(held);
        fixture.runtime.passes.add(newer.attemptId());

        fixture.check(newer);

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "check started", "check removed"), fixture.events);
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(older));
        assertTrue(fixture.checked.get(newer.attemptId()).verification().passed());
    }

    @Test
    void aPermitEndsTheCheckBeforeItPublishes() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Future<?> checking = startsChecking(HeldBuildFixture.checkOf(held));

        fixture.builds.publish(HeldBuildFixture.permitOf(held));

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "published with 0 checks", "destroyed with 0 checks"),
                fixture.events);
    }

    @Test
    void aPublicationIsNotClaimedBesideARunningCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));

        assertFalse(runs.claimPublication(HeldBuildFixture.permitOf(held)));
        assertEquals("ready", runs.find(held.runId()).orElseThrow().state());
    }

    /** The time a permit has left is the limit: none left ends no check, since nothing could be published after it. */
    @Test
    void aLimitThatIsOverEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));

        assertFalse(users.endChecks(held.runId(), Duration.ofSeconds(-1)));
        assertEquals(List.of(), fixture.runtime.removals);
    }

    @Test
    void aBuildCreatesNothingWhenTheCheckCannotBeEnded() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.removalFails = true;
        limit = Duration.ofMillis(200);
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        fixture.build(retry);

        assertEquals("RUNTIME_UNAVAILABLE", failureOf(retry).cause());
        assertEquals(HeldBuildUsers.IN_USE, failureOf(retry).detail());
        assertEquals(List.of("check started"), fixture.events, "no unit is created");
        assertEquals("ready", runs.find(held.runId()).orElseThrow().state(), "the held build still waits");
    }

    /** The removal that follows the check's own end is part of it: something left behind can hold the disk. */
    @Test
    void aCheckThatEndedAndLeftSomethingBehindIsNotOver() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        UUID ended = UUID.randomUUID();
        fixture.runtime.removalFails = true;

        assertFalse(users.end(held.runId(), List.of(ended), Duration.ofMillis(100)));
        assertTrue(fixture.runtime.removals.size() > 1, "a failed removal is tried again");
        fixture.runtime.removalFails = false;
        assertTrue(users.end(held.runId(), List.of(ended), Duration.ofMillis(100)));
    }

    @Test
    void aRemovalThatIsOwedWaitsForTheCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));
        runs.retire(held.runId(),
                new RunResult.RunFailed(held.runId(), "CANCELLED", "TEST superseded", false, null, List.of()));
        limit = Duration.ofMillis(100);

        fixture.builds.recover();

        assertEquals(List.of(), fixture.events, "the disk is not removed under a check");
        assertTrue(runs.awaitingRelease().stream().anyMatch(row -> row.execution().runId().equals(held.runId())),
                "the removal stays owed");
    }

    @Test
    void aCheckAndARetryOfAnotherBuildDoNotAffectEachOther() throws Exception {
        RunCommand.ExecuteWorkRun checkedBuild = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(checkedBuild);
        startsChecking(check);

        fixture.build(fixture.retryOf(fixture.waiting()));

        assertTrue(fixture.runtime.live.containsKey(check.attemptId()), "the other build's check runs on");
        assertEquals(List.of("check started", "launched with 1 checks", "destroyed with 1 checks"), fixture.events);
        assertNull(fixture.checked.get(check.attemptId()));
    }

    /** All three claims wait for whoever holds the build, so the later one always reads the earlier one's row. */
    @Test
    void everyClaimOfOneBuildWaitsForTheSameLock() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<WorkVerifyStore.Claim> checking;
        Future<Boolean> building;
        Future<Boolean> publishing;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            HeldBuildUsers.lock(holder, held.runId());
            checking = threads.submit(() -> verifies.claim(check));
            building = threads.submit(() -> runs.claim(retry));
            publishing = threads.submit(() -> runs.claimPublication(HeldBuildFixture.permitOf(held)));
            until(() -> claimsThatWait() == 3);
            assertFalse(checking.isDone() || building.isDone() || publishing.isDone());
            assertTrue(runs.claim(fixture.retryOf(fixture.command())), "a retry of another build waits for nobody");
            holder.commit();
        }
        boolean published = publishing.get(30, TimeUnit.SECONDS);
        assertTrue(building.get(30, TimeUnit.SECONDS));
        WorkVerifyStore.Answer answer = checking.get(30, TimeUnit.SECONDS).answer();
        assertFalse(published && answer == WorkVerifyStore.Answer.CLAIMED, "a check and a publication both started");
        assertEquals(WorkVerifyStore.Answer.REFUSED, verifies.claim(HeldBuildFixture.checkOf(held)).answer());
    }

    private int claimsThatWait() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted"); ResultSet row = ps.executeQuery()) {
            row.next();
            return row.getInt(1);
        } catch (java.sql.SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }
}
