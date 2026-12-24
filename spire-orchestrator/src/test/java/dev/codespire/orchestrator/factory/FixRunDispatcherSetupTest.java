package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The repository's switch and build setup in front of a dispatch, and which refusal is said first. A plain unit test. */
class FixRunDispatcherSetupTest extends FixRunDispatcherFixture {

    /** Two reads could join a switch that was on with a payment that was saved after it was turned off. */
    @Test
    void theSwitchAndTheSetupAreReadOnce() {
        assertInstanceOf(FixRunDispatcher.Dispatched.class, dispatch());

        assertEquals(1, setupReads);
    }

    /** A repository nobody switched on: the first sentence an author can pass on to an administrator. */
    @Test
    void aSwitchedOffRepositoryIsToldWhereToSwitchItOn() {
        switchedOn = false;
        setup = BuildDefaults.Defaults.none();

        assertEquals(FixSentences.SWITCHED_OFF, ((FixRunDispatcher.Refused) dispatch()).why(),
                "said before the missing setup, which nobody needs while the switch is off");
        assertTrue(plannedFor.isEmpty());
    }

    /** On with no build setup is refused with that reason, and nothing else runs in its place. */
    @Test
    void aRepositoryWithNoBuildSetupIsToldSo() {
        setup = BuildDefaults.Defaults.none();
        assertEquals(FixSentences.NO_BUILD_SETUP, ((FixRunDispatcher.Refused) dispatch()).why());

        resetToTheHappyPath();
        setup = FixSetupFixtures.build("a-harness-with-no-image", null, "API_KEY");
        assertTrue(((FixRunDispatcher.Refused) dispatch()).why().startsWith("No agent image is configured"));
    }

    /** The build setup names an agent image that can compile the repository, so a fix runs in it as a build does. */
    @Test
    void aFixRunsInTheAgentImageOfTheBuildSetup() {
        setup = FixSetupFixtures.build("codex", null, "API_KEY", "test-java");

        assertInstanceOf(FixRunDispatcher.Dispatched.class, dispatch());

        assertEquals("TEST-java-image", launched.getFirst().agentImage());
    }

    /** A name taken off the list is refused by name. The harness's own image could not compile what the fix writes. */
    @Test
    void anAgentImageThatIsNotListedIsRefusedAndNeverReplaced() {
        setup = FixSetupFixtures.build("codex", null, "API_KEY", "test-gone");

        FixRunDispatcher.Refused refused = assertInstanceOf(FixRunDispatcher.Refused.class, dispatch());

        assertTrue(refused.why().contains("does not list the agent image 'test-gone'"), refused.why());
        assertTrue(rows.isEmpty());
        assertTrue(launched.isEmpty());
        assertTrue(keyKindsAsked.isEmpty(), "no key is picked for it");
    }

    /** A pull request that cannot take a fix is said before a cap: waiting for the cap would not help its author. */
    @Test
    void anUnpushablePullRequestIsSaidBeforeTheCap() {
        cap = SpendGate.Decision.of(CapRefusal.callCapReached(42, 42));
        plan = new FixDispatch.Refused("that pull request is merged");

        assertEquals("that pull request is merged", ((FixRunDispatcher.Refused) dispatch()).why());
    }

    /** A fault is not a missing key: that answer would send an operator to add keys they have. */
    @Test
    void anUnreadablePoolIsSaidAsAFault() {
        FixRunDispatcher dispatcher = dispatcher();
        dispatcher.funding.pool = new HarnessCredentialPool() {
            @Override
            public Selection select(Optional<String> keyKind) {
                throw new IllegalStateException("The harness credential pool could not be read");
            }
        };

        FixRunDispatcher.Refused refused = assertInstanceOf(FixRunDispatcher.Refused.class,
                dispatcher.dispatch(REVIEW, REPO, THREAD, COMMENT, finding()));

        assertTrue(refused.why().contains("not a missing credential"), refused.why());
        assertTrue(rows.isEmpty());
    }
}
