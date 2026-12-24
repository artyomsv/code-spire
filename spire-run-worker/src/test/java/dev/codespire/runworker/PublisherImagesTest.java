package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A permit whose publisher has no image on this host: the pull must not use up the time of the permit. */
@QuarkusTest
class PublisherImagesTest extends HeldBuildCase {
    private final List<Runnable> pulls = new ArrayList<>();
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aBuildWhosePublisherImageIsGone() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.builds.images.threads = pulls::add;
        fixture.runtime.hasImage = false;
        fixture.runtime.duringPull = () -> fixture.runtime.hasImage = true;
    }

    private void assertPublished() {
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aPermitIsNotTakenBeforeTheImageIsHere() {
        fixture.builds.publish(permit);

        assertEquals("ready", rowOf(held).state());
        assertTrue(fixture.reported.contains(FakeDeclinedPermits.reportOf(permit)), "the orchestrator sends another one");
        assertEquals(1, pulls.size());
    }

    @Test
    void theNextPermitAfterThePullPublishes() {
        fixture.builds.publish(permit);
        pulls.getFirst().run();

        fixture.builds.publish(later(permit));

        assertPublished();
    }

    @Test
    void aPermitThatComesDuringThePullStartsNoOtherOne() {
        fixture.builds.publish(permit);

        fixture.builds.publish(later(permit));

        assertTrue(declined.isDeclined(later(permit)));
        assertEquals(1, pulls.size());
    }

    /** The arm then says itself why it could not make the publisher, and the delivery has an end. */
    @Test
    void afterAPullThatFailedThePermitIsTaken() {
        fixture.runtime.duringPull = () -> {
            throw new IllegalStateException("TEST registry away");
        };
        fixture.builds.publish(permit);
        pulls.getFirst().run();

        fixture.builds.publish(later(permit));

        assertPublished();
    }

    /** Another build or a person can bring the image back, and then the old failure must not use up a later permit. */
    @Test
    void anOldFailureIsForgottenWhenTheImageIsBack() {
        fixture.runtime.duringPull = () -> {
            throw new IllegalStateException("TEST registry away");
        };
        fixture.builds.publish(permit);
        pulls.getFirst().run();
        fixture.runtime.hasImage = true;
        fixture.builds.publish(later(permit));
        assertPublished();
        RunCommand.PublishWorkRun next = permitOf(fixture.waiting());
        fixture.runtime.hasImage = false;

        fixture.builds.publish(next);

        assertTrue(declined.isDeclined(next));
        assertEquals(2, pulls.size());
    }

    /** Nobody would try a permit again that is lost here. The recovery tries a claimed one again. */
    @Test
    void aDaemonThatDoesNotAnswerLosesNoPermit() {
        fixture.runtime.beforeTheImage = () -> {
            throw new IllegalStateException("TEST daemon text");
        };

        String logged = LoggedText.of(PublisherImages.class, () -> fixture.builds.publish(permit));

        assertPublished();
        assertEquals(List.of(), pulls);
        assertTrue(logged.contains("nobody could say"), logged);
        assertFalse(logged.contains("TEST daemon text"), logged);
    }

    /** The image can be pruned again, and then there is no old pull in the way. */
    @Test
    void anImageThatGoesAgainIsPulledAgain() {
        fixture.builds.publish(permit);
        pulls.getFirst().run();
        fixture.runtime.hasImage = false;

        fixture.builds.publish(later(permit));

        assertEquals(2, pulls.size());
    }

    /** Its publisher may have pushed, so its permit never goes back. */
    @Test
    void aPermitThatWasClaimedIsNotGivenBack() {
        assertTrue(publications.claim(permit));

        fixture.builds.publish(permit);

        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertEquals(List.of(), pulls);
    }
}
