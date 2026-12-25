package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.dockerjava.api.model.Container;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The egress proxy of a check that another worker took over while the proxy was made
 * (artyomsv/code-spire#677): it is never started.
 */
class DockerVerifyProxyStartIT {
    private static final PublicationKey KEY = new PublicationKey("a".repeat(64));
    private static final String IMAGE = "busybox:1.37.0";
    /** The questions after the two of the prepare container. */
    private static final int BEFORE_THE_NETWORK = 3;
    private static final int BEFORE_THE_PROXY_STARTS = 4;

    private final DockerUnits units = new DockerUnits();
    private final DockerRunRuntime runtime = units.runtime();
    private final UUID attempt = UUID.randomUUID();
    private final AtomicInteger questions = new AtomicInteger();
    private RunHandle held;

    @BeforeAll
    static void buildTheEgressProxyImage() {
        DockerUnits.buildTheEgressProxyImage();
    }

    @AfterEach
    void removeEverything() {
        try {
            if (held != null) {
                runtime.removeVerify(held, attempt);
                runtime.destroyHeld(held, KEY);
            }
        } finally {
            units.tearDown();
        }
    }

    @Test
    void aCheckThatIsLostBeforeItsNetworkMakesNoNetworkAndNoProxy() {
        heldBuild("network");

        VerifyRun run = runtime.verifyHeld(held, KEY, verify(), () -> questions.incrementAndGet() != BEFORE_THE_NETWORK);

        assertEquals(List.of(), run.checks());
        assertEquals(List.of(), networks());
        assertEquals(List.of("exited"), states(), "only the prepare container was made");
    }

    @Test
    void aProxyThatWasMadeIsNotStartedForAnotherWorkersCheck() {
        heldBuild("proxy");

        VerifyRun run = runtime.verifyHeld(held, KEY, verify(), () -> questions.incrementAndGet() != BEFORE_THE_PROXY_STARTS);

        assertEquals(List.of(), run.checks());
        assertEquals(List.of("created", "exited"), states(), "the proxy was made and not started");
        runtime.removeVerify(held, attempt);
        assertEquals(List.of(), states());
        assertEquals(List.of(), networks());
    }

    /** A pull can take minutes, so an answer from before it says nothing about the time after it. */
    @Test
    void theQuestionComesAfterThePullOfTheProxy() {
        heldBuild("pull");
        DockerRunRuntime withoutTheImage = new DockerRunRuntime(null,
                "spire-test-no-such-image-" + System.nanoTime() + ":never");

        withoutTheImage.verifyHeld(held, KEY, verify(), () -> {
            questions.incrementAndGet();
            return true;
        });

        assertEquals(BEFORE_THE_NETWORK - 1, questions.get());
    }

    private List<String> networks() {
        String network = DockerRunRuntime.volumeName(held.runId(), VerifyUnitSpec.VOLUME_PREFIX + attempt) + "-net";
        return runtime.client().listNetworksCmd().withNameFilter(network).exec().stream()
                .map(com.github.dockerjava.api.model.Network::getName).toList();
    }

    private List<String> states() {
        return runtime.client().listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.VERIFY_ATTEMPT_LABEL, attempt.toString())).exec().stream()
                .map(Container::getState).sorted().toList();
    }

    private void heldBuild(String suffix) {
        ContainerSpec quiet = new ContainerSpec(IMAGE, List.of("sh", "-c", "true"), Map.of(),
                List.of(Mount.writable("ws", "/workspace"), Mount.writable("handoff", "/handoff")));
        held = runtime.createHeld(new RunUnitSpec("TEST-verify-proxy-start-" + suffix, quiet, quiet,
                new ContainerSpec(IMAGE, List.of("sh", "-c", "true"), Map.of(), List.of(Mount.readOnly("handoff", "/handoff"))),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, 64L * 1024 * 1024, 500_000_000L, 16L * 1024 * 1024,
                Duration.ofSeconds(15)), KEY);
        runtime.salvage(held);
    }

    /** One check that would pass, behind a proxy of its own. */
    private VerifyUnitSpec verify() {
        String volume = VerifyUnitSpec.VOLUME_PREFIX + attempt;
        ContainerSpec prepare = new ContainerSpec(IMAGE,
                List.of("sh", "-c", "echo '{\"event\":\"prepared\",\"head\":\"" + "b".repeat(40) + "\"}'"), Map.of(),
                List.of(Mount.readOnly("handoff", "/handoff"), Mount.writable(volume, "/workspace")));
        ContainerSpec check = new ContainerSpec(IMAGE, List.of("true"), Map.of(),
                List.of(Mount.writable(volume, "/workspace")), List.of("/bin/sh", "-c"));
        return new VerifyUnitSpec(held.runId(), attempt, prepare, List.of(check), EnterpriseEnvironment.NONE,
                64L * 1024 * 1024, 500_000_000L, 16L * 1024 * 1024, Duration.ofSeconds(90))
                .withInternet(CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())));
    }
}
