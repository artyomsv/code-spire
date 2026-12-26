package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A fault that takes much of a permit's life, and what a living worker does then (artyomsv/code-spire#679). */
@QuarkusTest
class PermitTooLateTest extends PermitCase {

    private static final Duration LIFE = Duration.ofSeconds(8);

    private static void sleepsPastHalfOfIt() {
        try {
            TimeUnit.MILLISECONDS.sleep(LIFE.toMillis() / 2 + 200);
        } catch (InterruptedException stopped) {
            throw new AssertionError(stopped);
        }
    }

    /** A publisher that starts now would not be done before the permit ends, and that stops the item. */
    @Test
    void aPermitThatAFaultLeftTooShortGoesBack() {
        theFirstListFails();
        fixture.builds.handBacks.pause = wait -> {
            if (wait.equals(PermitTries.BETWEEN)) {
                sleepsPastHalfOfIt();
            }
        };
        permit = endingIn(LIFE);

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(), owners);
        assertTrue(declined.isDeclined(permit));
        permit = endingIn(Duration.ofSeconds(60)); // The next one has its whole life again.
        assertGivenBackAfterAFault();
    }

    /** It began in time, so only the claim itself can see that it is too late now. */
    @Test
    void aSecondTryThatIsSlowItselfClaimsNothing() {
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = this::isSlowOnce;
            throw new IllegalStateException("TEST daemon away");
        };
        permit = endingIn(LIFE);
        List<Boolean> claims = new ArrayList<>();
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                claims.add(publications.claim(request, tries));
                return claims.getLast();
            }
        };
        fixture.builds.publications.dataSource = dataSource; // For the reason of the refusal.

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(false), claims, "the look after the claim would give it back too");
        assertEquals(List.of(), owners);
        assertTrue(declined.isDeclined(permit));
        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }

    /** The claim is committed in time, and its answer comes late. */
    private void theSecondTryClaimsAndThen(Runnable meanwhile) {
        theFirstListFails();
        theClaimIsSlowAnd(meanwhile);
    }

    private void theClaimIsSlowAnd(Runnable meanwhile) {
        permit = endingIn(LIFE);
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                assertTrue(publications.claim(request, tries), "the case this test is for");
                sleepsPastHalfOfIt();
                meanwhile.run();
                return true;
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(), owners, "a publisher was asked for");
    }

    @Test
    void aClaimWhoseAnswerCameTooLateGoesBack() {
        theSecondTryClaimsAndThen(() -> { });

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }

    /** The claim itself is quick, and the row that it needs next comes late. */
    @Test
    void aClaimWhoseRowIsReadTooLateGoesBack() {
        AtomicInteger read = new AtomicInteger();
        WorkRunStore real = fixture.builds.store;
        theFirstListFails();
        permit = endingIn(LIFE);
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                boolean isClaimed = publications.claim(request, tries);
                fixture.builds.store = new WorkRunStore() {
                    @Override
                    public Optional<Held> find(String runId) {
                        fixture.builds.store = real;
                        read.incrementAndGet();
                        sleepsPastHalfOfIt();
                        return real.find(runId);
                    }
                };
                return isClaimed;
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(1, read.get(), "the case this test is for");
        assertEquals(List.of(), owners, "a publisher was asked for");
        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }

    /** Also when nothing failed before: the lost answer is the fault. */
    @Test
    void aLateClaimWhoseAnswerWasLostGoesBack() {
        String logged = LoggedText.of(WorkRunWorker.class, () -> theClaimIsSlowAnd(() -> {
            throw new IllegalStateException("TEST database away");
        }));

        assertEquals(1, times("it is tried again each second", logged), logged);
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }

    @Test
    void aGiveBackThatFailsOnceIsMadeAgain() {
        DeclinedPermits real = fixture.builds.declined;
        fixture.builds.declined = new DeclinedPermits() {
            @Override
            boolean giveBackOwn(RunCommand.PublishWorkRun request, String ownerId, String cause) {
                fixture.builds.declined = real;
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.declined.dataSource = dataSource;
        fixture.builds.declined.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);

        theSecondTryClaimsAndThen(() -> { });

        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }

    /** This worker's own time for it is over, and the permit lives on. */
    @Test
    void aPermitThatOutlivesItsTriesGoesBack() {
        fixture.builds.handBacks.limit = LIFE.dividedBy(2);
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = this::isSlowOnce;
            throw new IllegalStateException("TEST daemon away");
        };

        controlOf(fixture).onControl(permit);

        assertGivenBackAfterAFault();
    }

    @Test
    void aLateClaimThatAnotherWorkerTookOverIsLeftAlone() {
        theSecondTryClaimsAndThen(
                () -> change("UPDATE runworker.run_lease SET owner_id='TEST-other-worker' WHERE run_id=?", held.runId()));

        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertFalse(leases.find(held.runId()).orElseThrow().preserved());
    }

    @Test
    void aLateClaimThatCannotGoBackGivesItsLeaseBack() {
        AtomicInteger tried = new AtomicInteger();
        fixture.builds.declined = new DeclinedPermits() {
            @Override
            boolean giveBackOwn(RunCommand.PublishWorkRun request, String ownerId, String cause) {
                tried.incrementAndGet();
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.declined.dataSource = dataSource;
        fixture.builds.declined.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);

        theSecondTryClaimsAndThen(() -> { });

        assertEquals(3, tried.get(), "and never after the lease is back");
        assertEquals("publishing", rowOf(held).state());
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
    }

    private void isSlowOnce() {
        fixture.runtime.duringTheList = () -> { };
        sleepsPastHalfOfIt();
    }

    @Test
    void aLivingSiblingHasTheFirstWordForItToo() {
        theFirstListFails();
        permit = endingIn(LIFE);
        fixture.builds.handBacks.pause = wait -> {
            if (wait.equals(PermitTries.BETWEEN)) {
                sleepsPastHalfOfIt();
            } else {
                assertTheSiblingPublishes(permit);
            }
        };

        controlOf(fixture).onControl(permit);

        assertFalse(declined.isDeclined(permit));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** A slow arm is no fault. */
    @Test
    void aFirstTryThatWorksPublishesHoweverLateItIs() {
        fixture.runtime.duringTheList = this::isSlowOnce;

        controlOf(fixture).onControl(endingIn(LIFE));

        assertEquals(List.of(leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    private static int times(String said, String logged) {
        return logged.split(said, -1).length - 1;
    }

    /** The database is away for the whole permit: a line and a stack for each second would hide everything else. */
    @Test
    void aLongFaultIsLoggedAtItsStartAndAtItsEnd() {
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger tried = new AtomicInteger();
        fixture.builds.store = new WorkRunStore() {
            @Override
            boolean isUnsent(String runId) {
                asked.incrementAndGet();
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.declined = new DeclinedPermits() {
            @Override
            DeclinedRows.Standing standing(RunCommand.PublishWorkRun request) {
                tried.incrementAndGet();
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.handBacks.pause = wait -> TimeUnit.MILLISECONDS.sleep(50);
        RunCommand.PublishWorkRun brief = endingIn(Duration.ofSeconds(1));

        String logged = LoggedText.of(WorkRunWorker.class, () -> controlOf(fixture).onControl(brief));

        assertTrue(tried.get() > 2, "the case this test is for");
        assertEquals(1, times("it is tried again each second", logged), logged);
        assertEquals(1, times("does not try it again", logged), logged);
        assertEquals(1, asked.get(), "whether its answer is sent");
        assertEquals(List.of(held.runId() + " (its answer is not sent)"), fixture.builds.hand.names());
    }
}
