package dev.codespire.runworker;

import dev.codespire.contract.event.ToolImages;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.docker.DockerRunRuntime;
import dev.codespire.runtime.k8s.ClusterSelfCheck;
import dev.codespire.runtime.k8s.KubernetesRunRuntime;
import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import dev.codespire.runtime.k8s.RegistryImageReader;
import io.fabric8.kubernetes.client.KubernetesClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.http.HttpClient;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Where run units are placed.
 *
 * <p>A composition root, and the only place a runtime IMPLEMENTATION is named. Everything else
 * reads {@link RunRuntime} and {@code RuntimeCapabilities}, so the Kubernetes arm is a producer
 * change rather than an edit to the dispatch path — the same shape {@code ProviderClients} uses for
 * SCM adapters, and the reason the neutrality scan can allowlist composition roots by name.
 *
 * <p>{@code spire.run.runtime} picks the arm, with no default: an unset or unknown value refuses
 * startup. The cluster client and the cluster settings are asked for only when the Kubernetes arm is
 * picked, so a Docker worker never builds either.
 */
@ApplicationScoped
public class WorkerRuntimes {

    static final String RUNTIME_VARIABLE = "SPIRE_RUN_RUNTIME";

    /**
     * The private-registry credential is handed to the RUNTIME, never to a unit spec.
     *
     * <p>It authenticates an image pull and nothing else. Everything on a unit spec ends up on
     * a container, where {@code docker inspect} prints it and the agent process can read its
     * own environment -- so a registry password routed through the spec would be readable by
     * the untrusted half of the very unit it was needed to start (FR-F14). The Kubernetes arm
     * uses it only to read an image's manifest from its registry.
     */
    @Inject
    EnterpriseEnvironmentConfig enterprise;

    /** The image a unit's egress proxy runs (deploy/egress). Named here like the publisher image is. */
    @ConfigProperty(name = "spire.run.egress.image")
    String egressImage;

    @Inject
    AgentLimits limits = new AgentLimits();

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    @Inject
    Instance<KubernetesClient> kubernetesClients;

    @Inject
    Instance<KubernetesRuntimeSettings> kubernetesSettings;

    /**
     * Built once: the run arm, the sign-in arm and the self-check read the same config, and building it twice
     * would warn twice.
     */
    private KubernetesRuntimeConfig kubernetesConfig;

    @Produces
    @Singleton
    public RunRuntime runtime() {
        return select(runtimeName.orElse(null), kubernetesClients::get, this::kubernetesConfig);
    }

    /** The cluster self-check on the Kubernetes arm's client and config; asked for only when that arm is picked. */
    ClusterSelfCheck selfCheck() {
        return new ClusterSelfCheck(kubernetesClients.get(), kubernetesConfig());
    }

    /** The cluster client; asked for only when the Kubernetes arm is picked, by this root or the sign-in root. */
    KubernetesClient kubernetesClient() {
        return kubernetesClients.get();
    }

    /** The Kubernetes arm's config, built on first use; shared with the sign-in root. */
    synchronized KubernetesRuntimeConfig kubernetesConfig() {
        if (kubernetesConfig == null) {
            kubernetesConfig = kubernetesSettings.get().config();
        }
        return kubernetesConfig;
    }

    /**
     * What the host of this arm calls itself: the Docker daemon, or the namespace that has the units. Empty when a daemon
     * has no name to give ({@link RunHost} says what to do then).
     */
    Optional<String> hostId(RunRuntime arm) {
        return switch (arm) {
            case DockerRunRuntime docker -> docker.daemonId();
            case KubernetesRunRuntime cluster -> Optional.of(cluster.config().namespace());
            default -> Optional.empty();
        };
    }

    /** How a worker of this arm makes the image of a check that has tools: a cluster pulls it on any node, one daemon loads it. */
    static ToolImages toolImages(RuntimeType arm) {
        return switch (arm) {
            case DOCKER -> ToolImages.LOCAL;
            case KUBERNETES -> ToolImages.REGISTRY_REQUIRED;
        };
    }

    /** The arm named by {@code name}; each supplier is called only when the Kubernetes arm is picked. */
    RunRuntime select(String name, Supplier<KubernetesClient> client, Supplier<KubernetesRuntimeConfig> config) {
        return switch (selected(name)) {
            case DOCKER -> new DockerRunRuntime(enterprise.registryCredential().orElse(null), egressImage,
                    limits.taskLimit());
            case KUBERNETES -> new KubernetesRunRuntime(client.get(), config.get(),
                    new RegistryImageReader(HttpClient.newHttpClient(), enterprise.registryCredential().orElse(null)));
        };
    }

    /**
     * {@code docker} or {@code kubernetes}, refused otherwise. Shared with the sign-in arm and the seal's canary, so
     * the three cannot disagree about which runtime this worker is.
     */
    static RuntimeType selected(String name) {
        String normalised = name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
        return switch (normalised) {
            case "docker" -> RuntimeType.DOCKER;
            case "kubernetes" -> RuntimeType.KUBERNETES;
            default -> throw new IllegalStateException(RUNTIME_VARIABLE + " (spire.run.runtime) is "
                    + (normalised.isEmpty() ? "not set" : "\"" + name + "\"")
                    + "; set it to docker or kubernetes, the arm that places this worker's run units.");
        };
    }
}
