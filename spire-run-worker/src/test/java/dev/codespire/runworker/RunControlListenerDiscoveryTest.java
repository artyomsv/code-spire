package dev.codespire.runworker;

import static dev.codespire.runworker.RunControlListenerTest.CANCEL;
import static dev.codespire.runworker.RunControlListenerTest.RUN_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * M5: a cancel for a run that is not registered here reaches its unit through discovery on an arm that holds no
 * publication. The Kubernetes arm's create waits minutes for two pods and is not in the registry yet; its create
 * stops only when the unit's own cancel mark is set, which {@code runtime.cancel} does.
 */
class RunControlListenerDiscoveryTest {

    /** Units that exist but are not registered here: a create still running, or another replica's. */
    private static final class DiscoveringRuntime extends RunControlListenerTest.FakeRuntime {

        final List<RunHandle> units = new ArrayList<>();

        @Override
        public List<RunHandle> discoverUnits() {
            return List.copyOf(units);
        }
    }

    private final DiscoveringRuntime runtime = new DiscoveringRuntime();

    private RunControlListener listener() {
        RunControlListener listener = new RunControlListener();
        listener.hand = new WorkInHand();
        listener.runtime = runtime;
        listener.registry = new RunRegistry();
        listener.claims = new RunControlListenerTest.FakeClaims();
        return listener;
    }

    @Test
    void aCancelDuringCreateReachesTheUnitOfAnArmThatHoldsNoPublication() {
        runtime.units.add(new RunHandle("run::github:TEST-acme/app:s:2", "test-other-anchor"));
        runtime.units.add(new RunHandle(RUN_ID, "test-anchor"));

        listener().onControl(CANCEL);

        assertEquals(List.of(new RunHandle(RUN_ID, "test-anchor")), runtime.cancelled);
    }
}
