package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitInputs;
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

    /** Each check names its refusal or answers empty; they run in this order, and the first refusal wins. */
    private static final List<Function<RunUnitSpec, Optional<String>>> CHECKS = List.of(
            UnitRefusals::credentialProxyRefusal,
            UnitRefusals::imageRefusal,
            UnitRefusals::hostMountRefusal,
            UnitRefusals::reviewsOnlyRefusal,
            UnitRefusals::inputsRefusal,
            UnitRefusals::environmentRefusal,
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

    /** A unit that mounts another run's volume, or carries no inputs, is a build: this arm runs reviews only. */
    private static Optional<String> reviewsOnlyRefusal(RunUnitSpec spec) {
        boolean isReview = !mountsAnotherRunsVolume(spec) && spec.inputs() != null;
        return isReview ? Optional.empty() : Optional.of(KubernetesRunRuntime.REVIEWS_ONLY);
    }

    private static Optional<String> inputsRefusal(RunUnitSpec spec) {
        return bytesOf(spec.inputs().files()) > MAX_SECRET_BYTES ? Optional.of(INPUTS_TOO_LARGE) : Optional.empty();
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
