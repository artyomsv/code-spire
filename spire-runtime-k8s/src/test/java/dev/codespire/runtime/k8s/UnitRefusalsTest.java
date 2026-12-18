package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitInputs;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UnitRefusalsTest {

    private static final String RUN = UnitNamesTest.RUN;

    @Test
    void aProxiedReviewUnitIsNotRefused() {
        assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.proxiedReview(RUN)));
    }

    @Test
    void aUnitWithNoModelProxyIsRefused() {
        assertEquals(Optional.of("kubernetes_requires_credential_proxy"),
                UnitRefusals.of(TestUnits.withoutModelProxy(RUN)));
    }

    @Test
    void aUnitWithEgressOffIsRefused() {
        assertEquals(Optional.of("kubernetes_requires_credential_proxy"),
                UnitRefusals.of(TestUnits.egressOff(RUN)));
    }

    /** The fetch proxy and the proxy pod's policy allow 443 and 80 only: another port is refused by name, up front. */
    @Test
    void aForgeOnAPortOtherThanItsSchemesDefaultIsRefused() {
        assertEquals(Optional.of("kubernetes_forge_port_not_supported"),
                UnitRefusals.of(TestUnits.withRemote(RUN, "https://test-forge.example:8443/test-org/test-repo.git")));
        assertEquals(Optional.of("kubernetes_forge_port_not_supported"),
                UnitRefusals.of(TestUnits.withRemote(RUN, "http://test-forge.example:443/test-org/test-repo.git")));
    }

    @Test
    void aForgeOnItsSchemesDefaultPortIsNotRefused() {
        for (String remote : List.of("https://test-forge.example/test-org/test-repo.git",
                "https://test-forge.example:443/test-org/test-repo.git",
                "http://test-forge.example:80/test-org/test-repo.git")) {
            assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.withRemote(RUN, remote)), remote);
        }
    }

    @Test
    void aHostMountIsRefused() {
        assertEquals(Optional.of("kubernetes_has_no_host_mounts"), UnitRefusals.of(TestUnits.withHostMount(RUN)));
    }

    @Test
    void aMountOfAnotherRunsVolumeIsRefused() {
        assertEquals(Optional.of("kubernetes_cannot_build"), UnitRefusals.of(TestUnits.withForeignMount(RUN)));
    }

    /** A specification or plan run's unit: the publisher that cannot push, and no inputs. */
    @Test
    void aReadOnlyUnitWithNoInputsIsNotRefused() {
        assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.withoutInputs(RUN)));
    }

    /** Its publisher gets a pod of its own after the agent. */
    @Test
    void aUnitThatPushesIsNotRefused() {
        assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.pushing(RUN)));
    }

    /**
     * A permitted publisher is made by a permit, never as a unit. Inputs do not make a unit read-only either; only its
     * publisher does.
     */
    @Test
    void aPublisherThatIsPermittedOrUnknownIsRefusedEvenWithInputs() {
        for (String command : List.of("spire-publish-permitted", "TEST-other")) {
            assertEquals(Optional.of("kubernetes_cannot_build"),
                    UnitRefusals.of(TestUnits.withPublisherCommand(RUN, command)), command);
        }
    }

    @Test
    void aPublisherThatHidesItsCommandInAnEntrypointIsRefused() {
        assertEquals(Optional.of("kubernetes_cannot_build"),
                UnitRefusals.of(TestUnits.withPublisherEntrypoint(RUN)));
    }

    @Test
    void inputsOverTheBoundAreRefused() {
        assertEquals(Optional.of("inputs_too_large_for_kubernetes"), UnitRefusals.of(TestUnits.largeInputs(RUN)));
    }

    @Test
    void inputsOfTwoHundredTwentyFourKibibytesAreNotRefused() {
        assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.inputsOfTwoHundredTwentyFourKibibytes(RUN)));
    }

    @Test
    void inputsExactlyAtTheBoundAreNotRefused() {
        assertEquals(Optional.empty(),
                UnitRefusals.of(TestUnits.withInputsOfBytes(RUN, (int) UnitRefusals.MAX_SECRET_BYTES)));
    }

    @Test
    void anEnvironmentOverTheBoundIsRefused() {
        assertEquals(Optional.of("environment_too_large_for_kubernetes"),
                UnitRefusals.of(TestUnits.largeEnvironment(RUN)));
    }

    @Test
    void anEnvironmentExactlyAtTheBoundIsNotRefused() {
        assertEquals(Optional.empty(),
                UnitRefusals.of(TestUnits.withAgentEnvironmentOfBytes(RUN, (int) UnitRefusals.MAX_SECRET_BYTES)));
    }

    @Test
    void aUnitWithNoFetchHostIsRefused() {
        assertEquals(Optional.of("kubernetes_requires_fetch_host"),
                UnitRefusals.of(TestUnits.withoutFetchHost(RUN)));
    }

    @Test
    void anAgentImageWithNoPinIsRefusedBeforeAnyObject() {
        RunUnitSpec spec = TestUnits.proxiedReview(RUN);
        for (String image : List.of("TEST-agent", "TEST-agent:latest", "TEST-agent:", "registry.test:5000/TEST-agent")) {
            RunUnitSpec unpinned = spec.withAgent(new ContainerSpec(image, spec.agent().argv(),
                    spec.agent().environment(), spec.agent().mounts(), spec.agent().entrypoint()));
            assertEquals(Optional.of(UnitRefusals.IMAGE_NOT_PINNED), UnitRefusals.of(unpinned), image);
        }
    }

    @Test
    void anInitThatSetsAProxyVariableItselfIsRefusedBeforeAnyObject() {
        RunUnitSpec spec = TestUnits.proxiedReview(RUN);
        RunUnitSpec proxying = spec.withInit(new ContainerSpec(spec.init().image(), spec.init().argv(),
                Map.of("HTTPS_PROXY", "http://TEST-proxy.example:3128"), spec.init().mounts(),
                spec.init().entrypoint()));

        assertEquals(Optional.of(UnitRefusals.INIT_SETS_A_PROXY_VARIABLE), UnitRefusals.of(proxying));
    }

    /** Init's Secret holds the fetch proxy variables too, so a bound measured without them is not the Secret's. */
    @Test
    void initsEnvironmentIsMeasuredWithTheFetchProxyAdded() {
        RunUnitSpec spec = TestUnits.proxiedReview(RUN);
        long added = outsideBytes(withInitValue(spec, "")) - "TEST_BIG".length();
        RunUnitSpec atTheBound = withInitValue(spec,
                "x".repeat((int) (UnitRefusals.MAX_SECRET_BYTES - added - "TEST_BIG".length())));
        assertEquals(UnitRefusals.MAX_SECRET_BYTES, outsideBytes(atTheBound), "the old measure is exactly at the bound");

        assertEquals(Optional.of(UnitRefusals.ENVIRONMENT_TOO_LARGE), UnitRefusals.of(atTheBound));
    }

    private static RunUnitSpec withInitValue(RunUnitSpec spec, String value) {
        return spec.withInit(new ContainerSpec(spec.init().image(), spec.init().argv(), Map.of("TEST_BIG", value),
                spec.init().mounts(), spec.init().entrypoint()));
    }

    /** Init's environment as the outside placement gives it: the measure the refusal used before. */
    private static long outsideBytes(RunUnitSpec spec) {
        long total = 0;
        for (Map.Entry<String, String> entry : spec.environmentFor(spec.init()).entrySet()) {
            total += UnitInputs.bytesOf(entry.getKey()) + UnitInputs.bytesOf(entry.getValue());
        }
        return total;
    }

    @Test
    void aTagOrADigestIsPinned() {
        assertTrue(PodSupport.isPinned("registry.test:5000/TEST-agent:TEST"));
        assertTrue(PodSupport.isPinned("TEST-agent@sha256:" + "0".repeat(64)));
    }
}
