package dev.codespire.runworker;

import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.docker.DockerSignInRuntime;
import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import dev.codespire.runtime.k8s.KubernetesSignInRuntime;
import io.fabric8.kubernetes.client.KubernetesClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Where a trusted sign-in unit is placed (M3.5 part F; Kubernetes in M5 slice 5).
 *
 * <p>A composition root, separate from {@link WorkerRuntimes} because the two answer different ports,
 * and separate on purpose: the run arm is the path that spends money and holds the push credential, and
 * a screen's mechanism has no business being wired into it.
 *
 * <p>The arm follows {@code spire.run.runtime}, read the same way as the run arm. On Kubernetes the sign-in
 * arm uses the run arm's cluster client and cluster config, taken from {@link WorkerRuntimes} so the config
 * is built once; neither is asked for on Docker.
 */
@ApplicationScoped
public class WorkerSignInRuntime {

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    @Inject
    WorkerRuntimes runtimes;

    @Produces
    @Singleton
    public SignInRuntime signInRuntime() {
        return select(runtimeName.orElse(null), runtimes::kubernetesClient, runtimes::kubernetesConfig);
    }

    /** The arm named by {@code name}; each supplier is called only when the Kubernetes arm is picked. */
    static SignInRuntime select(String name, Supplier<KubernetesClient> client,
            Supplier<KubernetesRuntimeConfig> config) {
        return switch (WorkerRuntimes.selected(name)) {
            case DOCKER -> new DockerSignInRuntime();
            case KUBERNETES -> new KubernetesSignInRuntime(client.get(), config.get());
        };
    }
}
