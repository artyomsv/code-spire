package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitInputs;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What the Kubernetes arm will not run, each with a named detail. */
final class UnitRefusals {

    /** A Secret holds at most 1 MiB; the rest is headroom for names and encoding. */
    static final long MAX_SECRET_BYTES = 768 * 1024;

    static final String IMAGE_NOT_PINNED = "image_not_pinned";

    static final String ENVIRONMENT_TOO_LARGE = "environment_too_large_for_kubernetes";

    static final String INIT_SETS_A_PROXY_VARIABLE = "init_sets_a_proxy_variable";

    private UnitRefusals() {
    }

    static Optional<String> of(RunUnitSpec spec) {
        if (spec.modelProxy() == null || !spec.egress().proxiesTheAgent()) {
            return Optional.of("kubernetes_requires_credential_proxy");
        }
        for (ContainerSpec container : containers(spec)) {
            if (container != null && !PodSupport.isPinned(container.image())) {
                // Refused before any object: found while the pods are built, it would leave an anchor behind.
                return Optional.of(IMAGE_NOT_PINNED);
            }
        }
        if (!spec.hostMounts().isEmpty()) {
            return Optional.of("kubernetes_has_no_host_mounts");
        }
        if (mountsAnotherRunsVolume(spec)) {
            return Optional.of("kubernetes_reviews_only");
        }
        UnitInputs inputs = spec.inputs();
        if (inputs == null) {
            return Optional.of("kubernetes_reviews_only");
        }
        if (bytesOf(inputs.files()) > MAX_SECRET_BYTES) {
            return Optional.of("inputs_too_large_for_kubernetes");
        }
        Optional<String> environment = environmentRefusal(spec);
        if (environment.isPresent()) {
            return environment;
        }
        if (spec.fetchHosts().isEmpty()) {
            return Optional.of("kubernetes_requires_fetch_host");
        }
        return Optional.empty();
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
