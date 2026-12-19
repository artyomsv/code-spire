package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.HostMount;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitInputs;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Run units for tests. Placeholders only: TEST names, :TEST image tags, .example hosts, no real credential. */
final class TestUnits {

    static final String INPUTS_VOLUME = "inputs";
    static final String INPUTS_PATH = "/inputs";
    static final String FORGE_HOST = "test-forge.example";

    private static final String PUBLISHER_IMAGE = "TEST-publisher:TEST";

    private static final List<Mount> PUBLISHER_MOUNTS = List.of(Mount.writable("out", "/out"));

    private TestUnits() {
    }

    /** A review unit the Kubernetes arm accepts. */
    static RunUnitSpec proxiedReview(String runId) {
        return new Unit(runId).build();
    }

    static RunUnitSpec withoutModelProxy(String runId) {
        return new Unit(runId).withoutModelProxy().build();
    }

    /** Egress off, which a model proxy cannot be built with, so there is none either. */
    static RunUnitSpec egressOff(String runId) {
        return new Unit(runId).withEgressOff().build();
    }

    static RunUnitSpec withHostMount(String runId) {
        return new Unit(runId).withEnterprise(new EnterpriseEnvironment(
                List.of(new HostMount("/etc/TEST-ca.pem", "/etc/ssl/TEST-ca.pem")), Map.of())).build();
    }

    static RunUnitSpec withForeignMount(String runId) {
        return new Unit(runId).withAgentMount(Mount.ofRun("TEST-other-run", "checkpoint", "/checkpoint")).build();
    }

    static RunUnitSpec withoutInputs(String runId) {
        return new Unit(runId).withoutInputs().build();
    }

    /** The accepted review unit, inputs included, with a publisher that runs {@code command}. */
    static RunUnitSpec withPublisherCommand(String runId, String command) {
        return new Unit(runId).withPublisher(new ContainerSpec(PUBLISHER_IMAGE, List.of(command), Map.of(),
                PUBLISHER_MOUNTS)).build();
    }

    /** A fix: the publisher pushes, and the agent leaves its work on the volume the publisher reads. */
    static RunUnitSpec pushing(String runId) {
        return new Unit(runId).withoutInputs().withAgentMount(Mount.writable("handoff", "/handoff"))
                .withPublisher(new ContainerSpec(PUBLISHER_IMAGE, List.of("spire-publish"),
                        Map.of("TEST_WRITE", "TEST-write-credential"), List.of(Mount.readOnly("handoff", "/handoff"))))
                .build();
    }

    /** A work item's build: the publisher gates and holds, and the agent leaves its work where that publisher reads. */
    static RunUnitSpec held(String runId) {
        return new Unit(runId).withoutInputs().withAgentMount(Mount.writable("handoff", "/handoff"))
                .withPublisher(new ContainerSpec(PUBLISHER_IMAGE, List.of("spire-publish-held"),
                        Map.of("TEST_WRITE", "TEST-write-credential"), List.of(Mount.readOnly("handoff", "/handoff"))))
                .build();
    }

    /** A later plan step or a retried build: a held build whose clone reads the handoff that {@code previousRun} kept. */
    static RunUnitSpec continued(String runId, String previousRun) {
        return heldWithInitMount(runId, Mount.ofRun(previousRun, "handoff", "/checkpoint"));
    }

    /** A held build whose clone has one more mount. */
    static RunUnitSpec heldWithInitMount(String runId, Mount mount) {
        RunUnitSpec held = held(runId);
        List<Mount> mounts = new ArrayList<>(held.init().mounts());
        mounts.add(mount);
        return held.withInit(new ContainerSpec(held.init().image(), held.init().argv(), held.init().environment(), mounts));
    }

    /** What a permit publishes: the held unit, with the publisher that pushes the permitted head and a fresh credential. */
    static RunUnitSpec permitted(String runId) {
        RunUnitSpec held = held(runId);
        return held.withPublisher(new ContainerSpec(held.publisher().image(), List.of("spire-publish-permitted"),
                Map.of("TEST_WRITE", "TEST-fresh-credential"), held.publisher().mounts()));
    }

    /** A publisher whose arguments look read-only and whose entrypoint is the one that pushes. */
    static RunUnitSpec withPublisherEntrypoint(String runId) {
        return new Unit(runId).withPublisher(new ContainerSpec(PUBLISHER_IMAGE, List.of("spire-publish-none"), Map.of(),
                PUBLISHER_MOUNTS, List.of("spire-publish"))).build();
    }

    /** Inputs of exactly {@code bytes} UTF-8 bytes (key plus value). */
    static RunUnitSpec withInputsOfBytes(String runId, int bytes) {
        String name = "big.md";
        return new Unit(runId).withInputs(new UnitInputs(INPUTS_VOLUME, INPUTS_PATH,
                Map.of(name, "x".repeat(bytes - name.length())))).build();
    }

    static RunUnitSpec largeInputs(String runId) {
        return withInputsOfBytes(runId, (int) UnitRefusals.MAX_SECRET_BYTES + 1);
    }

    static RunUnitSpec inputsOfTwoHundredTwentyFourKibibytes(String runId) {
        return withInputsOfBytes(runId, 224 * 1024);
    }

    /** The agent's environment is exactly {@code bytes} UTF-8 bytes (key plus value). */
    static RunUnitSpec withAgentEnvironmentOfBytes(String runId, int bytes) {
        String name = "TEST_BIG";
        return new Unit(runId).withAgentEnvironment(Map.of(name, "x".repeat(bytes - name.length()))).build();
    }

    static RunUnitSpec largeEnvironment(String runId) {
        return withAgentEnvironmentOfBytes(runId, (int) UnitRefusals.MAX_SECRET_BYTES + 1);
    }

    /** Init clones {@code remote}, as the run worker's init environment names it. */
    static RunUnitSpec withRemote(String runId, String remote) {
        return new Unit(runId).withInitEnvironment(Map.of(UnitRefusals.REMOTE_URI_VARIABLE, remote)).build();
    }

    static RunUnitSpec withoutFetchHost(String runId) {
        return proxiedReview(runId).withFetchHosts(Set.of());
    }

    /** The accepted review unit, with one thing at a time changed by a named method. */
    private static final class Unit {

        private final String runId;

        private EnterpriseEnvironment enterprise = EnterpriseEnvironment.NONE;

        private EgressPolicy egress = new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("api.test-vendor.example"));

        private ContainerSpec modelProxy = new ContainerSpec("TEST-model-proxy:TEST", List.of(), Map.of(), List.of());

        private UnitInputs inputs = new UnitInputs(INPUTS_VOLUME, INPUTS_PATH, Map.of("context.md", "TEST context"));

        private ContainerSpec publisher = new ContainerSpec(PUBLISHER_IMAGE, List.of("spire-publish-none"), Map.of(),
                PUBLISHER_MOUNTS);

        private Map<String, String> agentEnvironment = Map.of();

        private Map<String, String> initEnvironment = Map.of();

        private final List<Mount> extraAgentMounts = new ArrayList<>();

        Unit(String runId) {
            this.runId = runId;
        }

        Unit withoutModelProxy() {
            modelProxy = null;
            return this;
        }

        Unit withEgressOff() {
            egress = EgressPolicy.OFF;
            return withoutModelProxy();
        }

        Unit withEnterprise(EnterpriseEnvironment environment) {
            enterprise = environment;
            return this;
        }

        Unit withAgentMount(Mount mount) {
            extraAgentMounts.add(mount);
            return this;
        }

        Unit withoutInputs() {
            inputs = null;
            return this;
        }

        Unit withPublisher(ContainerSpec container) {
            publisher = container;
            return this;
        }

        Unit withInputs(UnitInputs files) {
            inputs = files;
            return this;
        }

        Unit withInitEnvironment(Map<String, String> environment) {
            initEnvironment = environment;
            return this;
        }

        Unit withAgentEnvironment(Map<String, String> environment) {
            agentEnvironment = environment;
            return this;
        }

        RunUnitSpec build() {
            RunUnitSpec spec = new RunUnitSpec(runId, init(), agent(), publisher, enterprise, egress,
                    1L << 30, 1_000_000_000L, 1L << 30, Duration.ofMinutes(10));
            if (modelProxy != null) {
                spec = spec.withModelProxy(modelProxy);
            }
            if (inputs != null) {
                spec = spec.withInputs(inputs);
            }
            return spec.withFetchHosts(Set.of(FORGE_HOST));
        }

        private ContainerSpec init() {
            List<Mount> mounts = new ArrayList<>(List.of(Mount.writable("work", "/work")));
            if (inputs != null) {
                mounts.add(Mount.writable(INPUTS_VOLUME, INPUTS_PATH));
            }
            return new ContainerSpec("TEST-init:TEST", List.of("init"), initEnvironment, mounts);
        }

        private ContainerSpec agent() {
            List<Mount> mounts = new ArrayList<>(List.of(Mount.readOnly("work", "/work")));
            if (inputs != null) {
                mounts.add(Mount.readOnly(INPUTS_VOLUME, INPUTS_PATH));
            }
            mounts.addAll(extraAgentMounts);
            return new ContainerSpec("TEST-agent:TEST", List.of("review"), agentEnvironment, mounts);
        }
    }
}
