package dev.codespire.runtime;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * How the runtime authenticates a PULL from a private registry (FR-F14).
 *
 * <p>Held by the runtime, never by a {@link RunUnitSpec} and never by a {@link ContainerSpec}. The
 * distinction is the requirement: an operator's agent image commonly lives in a private registry,
 * so the pull needs a credential — but the CONTAINER must not carry one, because
 * {@code docker inspect} prints a container's environment and labels, and the agent process can
 * read its own environment. A credential that only ever reaches the pull command is invisible to
 * both.
 *
 * <p>{@code registry} is the host the credential is for ({@code registry.acme.example}, or
 * {@code registry-1.docker.io} for Docker Hub). It is matched against the image reference so a
 * private credential is not offered to a public registry — an image pulled from Docker Hub must not
 * present a corporate password to it.
 */
public record RegistryCredential(String registry, String username, String secret) {

    /**
     * How a login for the whole of Docker Hub must be named for a Docker daemon. It knows Docker Hub by its old address: a
     * daemon with the containerd image store does not use a login that is named for {@code docker.io}, and the pull is
     * anonymous. A kubelet has the same rule for a login of a whole host.
     */
    public static final String DOCKER_HUB_LOGIN = "https://index.docker.io/v1/";

    /** The one host that answers the registry API of Docker Hub. */
    private static final String DOCKER_HUB_API = "registry-1.docker.io";

    private static final Set<String> DOCKER_HUB = Set.of("docker.io", "index.docker.io", DOCKER_HUB_API);

    public RegistryCredential {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(secret, "secret");
        if (registry.isBlank()) {
            throw new IllegalArgumentException("a registry credential must name the registry it is for");
        }
        if (secret.isBlank()) {
            throw new IllegalArgumentException("a registry credential has no secret");
        }
    }

    /** Whether the login is for Docker Hub, whichever of its names an operator typed. */
    public boolean isForDockerHub() {
        return DOCKER_HUB.contains(registry.toLowerCase(Locale.ROOT));
    }

    /**
     * Masked, because a record prints every component and {@code log.info("pulling with {}", cred)}
     * is the obvious line to write. The registry and username are kept: they are what an operator
     * needs to see when a pull is refused, and neither is a secret.
     */
    @Override
    public String toString() {
        return "RegistryCredential[registry=" + registry + ", username=" + username + ", secret=***]";
    }
}
