package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.docker.DockerSignInRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Optional;

/**
 * Where a trusted sign-in unit is placed (M3.5 part F).
 *
 * <p>A composition root, separate from {@link WorkerRuntimes} because the two answer different ports,
 * and separate on purpose: the run arm is the path that spends money and holds the push credential, and
 * a screen's mechanism has no business being wired into it.
 *
 * <p>The arm follows {@code spire.run.runtime}, read the same way as the run arm. Kubernetes has no
 * sign-in arm yet (M5 slice 1 places review units only), so there every sign-in is refused with the
 * reason rather than started on a Docker daemon the deployment may not have.
 */
@ApplicationScoped
public class WorkerSignInRuntime {

    static final String KUBERNETES_REFUSAL = "subscription sign-in is not available on Kubernetes yet";

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    @Produces
    @Singleton
    public SignInRuntime signInRuntime() {
        return switch (WorkerRuntimes.selected(runtimeName.orElse(null))) {
            case DOCKER -> new DockerSignInRuntime();
            case KUBERNETES -> new RefusingSignInRuntime(RuntimeType.KUBERNETES, KUBERNETES_REFUSAL);
        };
    }
}
