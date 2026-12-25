package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.UnitInputs;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.secrets.NetworkAddresses;
import java.net.Inet4Address;
import java.net.InetAddress;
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

    static final String CANNOT_BUILD = "kubernetes_cannot_build";

    static final String INIT_SETS_A_PROXY_VARIABLE = "init_sets_a_proxy_variable";

    static final String CREDENTIAL_PROXY_REQUIRED = "kubernetes_requires_credential_proxy";

    static final String NO_HOST_MOUNTS = "kubernetes_has_no_host_mounts";

    static final String INPUTS_TOO_LARGE = "inputs_too_large_for_kubernetes";

    static final String FETCH_HOST_REQUIRED = "kubernetes_requires_fetch_host";

    /** What that proxy can reach, and the hosts it is not used for, would be open to the agent. */
    static final String BEHIND_CORPORATE_PROXY = "agent_internet_behind_corporate_proxy";

    /** A review may hold a stranger's code. The run worker never asks for this; the arm does not rely on that. */
    static final String INTERNET_NEEDS_A_PUSHING_RUN = "agent_internet_only_for_code";

    static final String FORGE_PORT_NOT_SUPPORTED = "kubernetes_forge_port_not_supported";

    /** The link and the data key of a build store are for the clone and the publishers only. */
    static final String STORE_VALUE_ON_THE_AGENT = "store_value_on_the_agent";

    /** The clone's link is no web address, or it is plain http with no private address that the run worker checked. */
    static final String STORE_LINK_NOT_USABLE = "store_link_not_usable";

    /** The publisher image's command that reads the handoff, prints it and holds no credential (ReadOnlyPublisherMain). */
    static final String READ_ONLY_PUBLISHER = "spire-publish-none";

    /** The publisher that gates and pushes; started with {@code --agent-ended} here ({@link PublisherPod}). */
    static final String PUSHING_PUBLISHER = "spire-publish";
    /** The publisher of a held build, which gates and reports a checkpoint and never pushes; with {@code --agent-ended} too. */
    static final String HELD_PUBLISHER = "spire-publish-held";
    /** A held unit carries a hold from its first object, so only {@code createHeld} makes one. */
    static final String HELD_NEEDS_A_HOLD = "kubernetes_held_unit_needs_a_hold";

    /** The clone's remote, as the publisher image's clone reads it (CloneMain). */
    static final String REMOTE_URI_VARIABLE = "SPIRE_REMOTE_URI";

    private static final Map<String, Integer> DEFAULT_PORTS = Map.of("https", 443, "http", 80);

    /** Each check names its refusal or answers empty; they run in this order, and the first refusal wins. */
    private static final List<Function<RunUnitSpec, Optional<String>>> CHECKS = List.of(
            UnitRefusals::credentialProxyRefusal,
            UnitRefusals::imageRefusal,
            UnitRefusals::hostMountRefusal,
            UnitRefusals::buildRefusal,
            UnitRefusals::inputsRefusal,
            UnitRefusals::environmentRefusal,
            UnitRefusals::forgePortRefusal,
            UnitRefusals::fetchHostRefusal,
            UnitRefusals::webRefusal,
            UnitRefusals::storeRefusal);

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

    static void require(RunUnitSpec spec) {
        of(spec).ifPresent(reason -> {
            throw new UnitRefusedException(spec.runId(), reason);
        });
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
     * Three kinds of unit run here, told apart by the publisher's command alone. {@code spire-publish-none} cannot push (a
     * review, a specification, a plan) and stays as a native sidecar. {@code spire-publish} pushes ({@code /fix}, a manual
     * run) and {@code spire-publish-held} gates a held build; each gets a pod of its own after the agent. Any other
     * publisher is a build this arm cannot run, and so is a mount of another run's volume that is not the one checkpoint
     * a held build's clone reads ({@link CheckpointClaim}). An entrypoint would replace the command this reads, so a
     * publisher that has one is refused.
     */
    private static Optional<String> buildRefusal(RunUnitSpec spec) {
        boolean known = runs(spec, READ_ONLY_PUBLISHER) || writesToTheClaim(spec);
        return known && CheckpointClaim.isTheOnlyForeignMount(spec) ? Optional.empty()
                : Optional.of(CANNOT_BUILD);
    }

    /**
     * Whether the agent's work goes to the claim, for a publisher that runs after the agent in a pod of its own: a run
     * that pushes, or a held build. It decides the claim, that no publisher Secret is made with the unit, that the unit
     * pod has no publisher, that the clone's Secret must go before the agent runs, and that the agent may have a web pod.
     */
    static boolean writesToTheClaim(RunUnitSpec spec) {
        return runs(spec, PUSHING_PUBLISHER) || isHeld(spec);
    }

    /** Whether the unit is a held build: its late publisher is a gate, and its work waits for a permit. */
    static boolean isHeld(RunUnitSpec spec) {
        return runs(spec, HELD_PUBLISHER);
    }

    private static boolean runs(RunUnitSpec spec, String command) {
        return spec.publisher().entrypoint() == null && spec.publisher().argv().equals(List.of(command));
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

    private static Optional<String> webRefusal(RunUnitSpec spec) {
        if (spec.web() == null) {
            return Optional.empty();
        }
        if (!writesToTheClaim(spec)) {
            return Optional.of(INTERNET_NEEDS_A_PUSHING_RUN);
        }
        return spec.enterprise().upstreamProxy().isPresent() ? Optional.of(BEHIND_CORPORATE_PROXY) : Optional.empty();
    }

    private static Optional<String> storeRefusal(RunUnitSpec spec) {
        if (spec.agent().environment().keySet().stream().anyMatch(name -> name.startsWith(StoreLink.PREFIX))) {
            return Optional.of(STORE_VALUE_ON_THE_AGENT);
        }
        try {
            boolean isUsable = StoreLink.of(spec.init())
                    .map(link -> !link.isPlain() || isPrivateIpv4(link.address())).orElse(true);
            return isUsable ? Optional.empty() : Optional.of(STORE_LINK_NOT_USABLE);
        } catch (IllegalArgumentException notALink) {
            return Optional.of(STORE_LINK_NOT_USABLE);
        }
    }

    /** Four numbers and nothing shorter: the proxy's filter compares this text. */
    private static boolean isPrivateIpv4(String address) {
        if (address == null) {
            return false;
        }
        try {
            InetAddress literal = InetAddress.ofLiteral(address);
            return literal instanceof Inet4Address && literal.getHostAddress().equals(address)
                    && NetworkAddresses.isPrivate(literal);
        } catch (IllegalArgumentException aName) {
            return false;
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

    private static long bytesOf(Map<String, String> entries) {
        long total = 0;
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            total += UnitInputs.bytesOf(entry.getKey()) + UnitInputs.bytesOf(entry.getValue());
        }
        return total;
    }
}
