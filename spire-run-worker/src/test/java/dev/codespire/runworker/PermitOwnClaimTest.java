package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A try gives back only a claim that it made itself (artyomsv/code-spire#679). A recovery of the same worker has the same
 * owner, and this arm keeps the mark of a started publisher for itself, so no row would refuse to give its publication back.
 */
@QuarkusTest
class PermitOwnClaimTest extends PermitCase {

    private static final Duration LIFE = Duration.ofSeconds(8);

    private static void sleepsPastHalfOfIt() {
        try {
            TimeUnit.MILLISECONDS.sleep(LIFE.toMillis() / 2 + 200);
        } catch (InterruptedException stopped) {
            throw new AssertionError(stopped);
        }
    }

    /** @param second what the second claim does; each later one is refused */
    private void theClaimsAre(Supplier<HeldClaim> first, Supplier<HeldClaim> second) {
        fixture.builds.publications = new WorkPublicationClaims() {
            private int asked;

            @Override
            HeldClaim attempt(RunCommand.PublishWorkRun request, WaitLimit wait) {
                asked++;
                return asked == 1 ? first.get() : asked == 2 ? second.get() : HeldClaim.REFUSED;
            }
        };
        fixture.builds.publications.dataSource = dataSource; // For the reason of a refusal.
    }

    private HeldClaim theClaim() {
        return publications.attempt(permit, WaitLimit.of(Duration.ofSeconds(30)));
    }

    private HeldClaim theClaimWithoutItsAnswer() {
        assertTrue(theClaim().isClaimed(), "the case this test is for");
        throw new WorkPublicationClaims.Unanswered(new SQLException("TEST answer lost"));
    }

    private static HeldClaim noAnswer() {
        throw new IllegalStateException("TEST database away");
    }

    /** The build is pushed, and the row does not say so. */
    private void theRecoveryPublishesAndCannotStoreIt() {
        WorkRunStore real = fixture.builds.store;
        StoresByHand failing = new StoresByHand(new StoresByHand.Tables(
                FailingDatabase.refusing(dataSource, "SET final_result=?"), mapper, encryption), fixture.runtime, limitedUsers());
        failing.runs.leases = leases; // The same worker.
        fixture.builds.store = failing.runs;

        fixture.builds.recover();

        fixture.builds.store = real;
        assertEquals(List.of(leases.ownerId()), owners, "the case this test is for");
        assertEquals("publishing", rowOf(held).state(), "the case this test is for");
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "the case this test is for");
    }

    /** The first try claims, a recovery publishes before the second one, and that one fails. */
    private void assertNotGivenBackWhen(Supplier<HeldClaim> second) {
        permit = endingIn(LIFE);
        theClaimsAre(this::theClaimWithoutItsAnswer, second);
        fixture.builds.handBacks.pause = wait -> {
            if (owners.isEmpty()) {
                theRecoveryPublishesAndCannotStoreIt();
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(1, owners.size());
        assertEquals("publishing", rowOf(held).state(), "the next permit would publish it a second time");
        assertFalse(declined.isDeclined(permit));
    }

    @Test
    void aLateTryDoesNotGiveBackWhatARecoveryPublished() {
        assertNotGivenBackWhen(() -> {
            sleepsPastHalfOfIt();
            return noAnswer();
        });
    }

    @Test
    void aStopDoesNotGiveBackWhatARecoveryPublished() {
        assertNotGivenBackWhen(() -> {
            stops();
            return noAnswer();
        });
    }

    @Test
    void aLateClaimGoesBackAfterATryThatClaimedNothing() {
        permit = endingIn(LIFE);
        theClaimsAre(PermitOwnClaimTest::noAnswer, () -> {
            HeldClaim claim = theClaim();
            sleepsPastHalfOfIt();
            return claim;
        });

        controlOf(fixture).onControl(permit);

        permit = endingIn(Duration.ofSeconds(60)); // The next one has its whole life again.
        assertGivenBackAfterAFault();
    }

    /** Only the commit can leave a claim behind, and a real one says so. */
    @Test
    void aCommitWhoseAnswerIsLostTooLateGoesBack() {
        permit = endingIn(LIFE);
        publications.dataSource = FailingDatabase.losingTheAnswerOfACommit(dataSource, PermitOwnClaimTest::sleepsPastHalfOfIt);

        controlOf(fixture).onControl(permit);

        permit = endingIn(Duration.ofSeconds(60));
        assertGivenBackAfterAFault();
    }
}
