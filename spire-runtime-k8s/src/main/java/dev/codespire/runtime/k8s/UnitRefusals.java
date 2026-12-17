package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitInputs;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** What the Kubernetes arm will not run, each with a named detail. */
final class UnitRefusals {

    /** A Secret holds at most 1 MiB; the rest is headroom for names and encoding. */
    static final long MAX_SECRET_BYTES = 768 * 1024;

    static final String IMAGE_NOT_PINNED = "image_not_pinned";

    static final String ENVIRONMENT_TOO_LARGE = "environment_too_large_for_kubernetes";

    static final String INIT_SETS_A_PROXY_VARIABLE = "init_sets_a_proxy_variable";

    static final String CREDENTIAL_PROXY_REQUIRED = "kubernetes_requires_credential_proxy";

    static final String NO_HOST_MOUNTS = "kubernetes_has_no_host_mounts";

    static final String INPUTS_TOO_LARGE = "inputs_too_large_for_kubernetes";

    static final String FETCH_HOST_REQUIRED = "kubernetes_requires_fetch_host";

    static final String FORGE_PORT_NOT_SUPPORTED = "kubernetes_forge_port_not_supported";

    /** The publisher image's command that reads the handoff, prints it and holds no credential (ReadOnlyPublisherMain). */
    static final String READ_ONLY_PUBLISHER = "spire-publish-none";

    /** The clone's remote, as the publisher image's clone reads it (CloneMain). */
    static final String REMOTE_URI_VARIABLE = "SPIRE_REMOTE_URI";

    private static final Map<String, Integer> DEFAULT_PORTS = Map.of("https", 443, "http", 80);

    /** Each check names its refusal or answers empty; they run in this order, and the first refusal wins. */
    private static final List<Function<RunUnitSpec, Optional<String>>> CHECKS = List.of(
            UnitRefusals::credentialProxyRefusal,
            UnitRefusals::imageRefusal,
            UnitRefusals::hostMountRefusal,
            UnitRefusals::readOnlyRefusal,
            UnitRefusals::inputsRefusal,
            UnitRefusals::environmentRefusal,
            UnitRefusals::forgePortRefusal,
            UnitRefusals::fetchHostRefusal);

    private UnitRefusals() {
    }

    static Optional<String> of(RunUnitSpec spec) {
        for (Function<RunUnitSpec, Optional<String>> check : CHECKS) {
            Optional<String> refusal = check.apply(spec);
            if (refusal.isPresent()) {
                return refusal;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> credentialProxyRefusal(RunUnitSpec spec) {
        boolean proxied = spec.modelProxy() != null && spec.egress().proxiesTheAgent();
        return proxied ? Optional.empty() : Optional.of(CREDENTIAL_PROXY_REQUIRED);
    }

    /** Refused before any object: found while the pods are built, it would leave an anchor behind. */
    private static Optional<String> imageRefusal(RunUnitSpec spec) {
        for (ContainerSpec container : containers(spec)) {
            if (container != null && !PodSupport.isPinned(container.image())) {
                return Optional.of(IMAGE_NOT_PINNED);
            }
        }
        return Optional.empty();
    }

    private static Optional<String> hostMountRefusal(RunUnitSpec spec) {
        return spec.hostMounts().isEmpty() ? Optional.empty() : Optional.of(NO_HOST_MOUNTS);
    }

    /**
     * A review, a specification or a plan: its publisher is the one that cannot push, and the one that can stay as a
     * native sidecar ({@code --stay-until-term}). Any other publisher, or a mount of another run's volume, is a build.
     * An entrypoint would replace the command this reads, so a publisher that has one is refused too.
     */
    private static Optional<String> readOnlyRefusal(RunUnitSpec spec) {
        ContainerSpec publisher = spec.publisher();
        boolean readOnly = publisher.entrypoint() == null && publisher.argv().equals(List.of(READ_ONLY_PUBLISHER));
        return readOnly && !mountsAnotherRunsVolume(spec) ? Optional.empty()
                : Optional.of(KubernetesRunRuntime.CANNOT_BUILD);
    }

    /** A specification or plan run carries no inputs. */
    private static Optional<String> inputsRefusal(RunUnitSpec spec) {
        boolean tooLarge = spec.inputs() != null && bytesOf(spec.inputs().files()) > MAX_SECRET_BYTES;
        return tooLarge ? Optional.of(INPUTS_TOO_LARGE) : Optional.empty();
    }

    /**
     * The fetch proxy and the proxy pod's policy allow CONNECT on 443 and 80 only, so a forge on any other port could
     * not be cloned; it is refused here, by name, rather than failing later as a generic clone error.
     */
    private static Optional<String> forgePortRefusal(RunUnitSpec spec) {
        String remote = spec.init().environment().get(REMOTE_URI_VARIABLE);
        if (remote == null) {
            return Optional.empty();
        }
        try {
            URI uri = URI.create(remote);
            boolean isDefaultPort = uri.getPort() == -1
                    || Integer.valueOf(uri.getPort()).equals(DEFAULT_PORTS.get(uri.getScheme()));
            return isDefaultPort ? Optional.empty() : Optional.of(FORGE_PORT_NOT_SUPPORTED);
        } catch (IllegalArgumentException notAUri) {
            return Optional.empty();
        }
    }

    private static Optional<String> fetchHostRefusal(RunUnitSpec spec) {
        return spec.fetchHosts().isEmpty() ? Optional.of(FETCH_HOST_REQUIRED) : Optional.empty();
    }

    /**
     * Each container's environment as UnitSecrets writes it: init's from {@code environmentBehindFetch}, which adds the
     * fetch proxy and refuses an init that sets a proxy variable itself. Measured on any other map, the bound would not
     * be the Secret's size, and the collision would throw from UnitSecrets after the anchor exists.
     */
    private static Optional<String> environmentRefusal(RunUnitSpec spec) {
        Map<String, String> init;
        try {
            init = spec.environmentBehindFetch(spec.init());
        } catch (IllegalArgumentException collision) {
            return Optional.of(INIT_SETS_A_PROXY_VARIABLE);
        }
        if (bytesOf(init) > MAX_SECRET_BYTES) {
            return Optional.of(ENVIRONMENT_TOO_LARGE);
        }
        for (ContainerSpec container : List.of(spec.agent(), spec.publisher(), spec.modelProxy())) {
            if (bytesOf(spec.environmentFor(container)) > MAX_SECRET_BYTES) {
                return Optional.of(ENVIRONMENT_TOO_LARGE);
            }
        }
        return Optional.empty();
    }

    private static ContainerSpec[] containers(RunUnitSpec spec) {
        return new ContainerSpec[] {spec.init(), spec.agent(), spec.publisher(), spec.modelProxy()};
    }

    private static boolean mountsAnotherRunsVolume(RunUnitSpec spec) {
        for (ContainerSpec container : containers(spec)) {
            for (Mount mount : container.mounts()) {
                if (mount.run() != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static long bytesOf(Map<String, String> entries) {
        long total = 0;
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            total += UnitInputs.bytesOf(entry.getKey()) + UnitInputs.bytesOf(entry.getValue());
        }
        return total;
    }
}
