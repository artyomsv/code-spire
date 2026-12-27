package dev.codespire.runtime.k8s;

import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the Kubernetes arm needs from its deployment: where units run, which images carry the publisher and the
 * egress proxy, and how the cluster's network policy is proven before a unit starts.
 *
 * @param store where a build store is that is not on a public address, or null when no pod needs a way to one
 */
public record KubernetesRuntimeConfig(String namespace, String publisherImage, String egressImage,
                                      List<String> sealCanaries, String apiCanary, String dnsAddress,
                                      String dnsNamespace, Map<String, String> dnsLabels,
                                      List<String> extraAllowedCidrs, List<String> extraDeniedCidrs,
                                      int sealRounds, Duration sealTimeout, Duration sealDeadline,
                                      Duration unitStartTimeout, Duration initTimeout,
                                      String agentRequestCpu, String agentRequestMemory, NodeCanary nodeCanary,
                                      PublishSettings publish, List<String> agentAllowedCidrs,
                                      StorePeer store) {

    private static final int MAX_PORT = 65_535;

    /**
     * Whether each pod's seal also probes its own node's kubelet. The kubelet always listens, so on a cluster that
     * enforces nothing the seal fails even when the worker's own canary is not listening (a restarted worker, an old
     * pod IP). {@code NONE} is for network plugins that do not govern a pod's traffic to its own node.
     */
    public enum NodeCanary { KUBELET, NONE }

    public KubernetesRuntimeConfig {
        requireText(namespace, "namespace");
        requireText(publisherImage, "publisherImage");
        requireText(egressImage, "egressImage");
        Objects.requireNonNull(sealCanaries, "sealCanaries");
        if (sealCanaries.isEmpty()) {
            throw new IllegalArgumentException("the Kubernetes arm needs at least one seal canary");
        }
        sealCanaries = List.copyOf(sealCanaries);
        for (String canary : sealCanaries) {
            requireLiteralAddress(canary, "seal canary");
        }
        // M5-FR-47: the unit pod's seal always probes the API server too.
        requireLiteralAddress(apiCanary, "apiCanary");
        requireAddress(dnsAddress, "dnsAddress");
        requireText(dnsNamespace, "dnsNamespace");
        dnsLabels = dnsLabels == null ? Map.of() : Map.copyOf(dnsLabels);
        extraAllowedCidrs = extraAllowedCidrs == null ? List.of() : List.copyOf(extraAllowedCidrs);
        extraDeniedCidrs = extraDeniedCidrs == null ? List.of() : List.copyOf(extraDeniedCidrs);
        Objects.requireNonNull(nodeCanary, "nodeCanary");
        Objects.requireNonNull(publish, "publish");
        agentAllowedCidrs = agentAllowedCidrs == null ? List.of() : List.copyOf(agentAllowedCidrs);
    }

    /** With the default disk and publish timeout, no private block for an agent, and no way to a private build store. */
    public KubernetesRuntimeConfig(String namespace, String publisherImage, String egressImage,
                                   List<String> sealCanaries, String apiCanary, String dnsAddress,
                                   String dnsNamespace, Map<String, String> dnsLabels,
                                   List<String> extraAllowedCidrs, List<String> extraDeniedCidrs,
                                   int sealRounds, Duration sealTimeout, Duration sealDeadline,
                                   Duration unitStartTimeout, Duration initTimeout,
                                   String agentRequestCpu, String agentRequestMemory, NodeCanary nodeCanary) {
        this(namespace, publisherImage, egressImage, sealCanaries, apiCanary, dnsAddress, dnsNamespace, dnsLabels,
                extraAllowedCidrs, extraDeniedCidrs, sealRounds, sealTimeout, sealDeadline, unitStartTimeout, initTimeout,
                agentRequestCpu, agentRequestMemory, nodeCanary, PublishSettings.DEFAULTS, List.of(), null);
    }

    /** This config with another disk and publish timeout; every other component as it is. */
    public KubernetesRuntimeConfig withPublish(PublishSettings settings) {
        return new KubernetesRuntimeConfig(namespace, publisherImage, egressImage, sealCanaries, apiCanary,
                dnsAddress, dnsNamespace, dnsLabels, extraAllowedCidrs, extraDeniedCidrs, sealRounds, sealTimeout,
                sealDeadline, unitStartTimeout, initTimeout, agentRequestCpu, agentRequestMemory, nodeCanary, settings,
                agentAllowedCidrs, store);
    }

    /** This config with the private blocks an agent's host list may reach, such as a package registry's. */
    public KubernetesRuntimeConfig withAgentAllowedCidrs(List<String> cidrs) {
        return new KubernetesRuntimeConfig(namespace, publisherImage, egressImage, sealCanaries, apiCanary,
                dnsAddress, dnsNamespace, dnsLabels, extraAllowedCidrs, extraDeniedCidrs, sealRounds, sealTimeout,
                sealDeadline, unitStartTimeout, initTimeout, agentRequestCpu, agentRequestMemory, nodeCanary, publish, cidrs,
                store);
    }

    /** This config with a way to a build store on a private address or in the cluster; null opens none. */
    public KubernetesRuntimeConfig withStore(StorePeer peer) {
        return new KubernetesRuntimeConfig(namespace, publisherImage, egressImage, sealCanaries, apiCanary,
                dnsAddress, dnsNamespace, dnsLabels, extraAllowedCidrs, extraDeniedCidrs, sealRounds, sealTimeout,
                sealDeadline, unitStartTimeout, initTimeout, agentRequestCpu, agentRequestMemory, nodeCanary, publish,
                agentAllowedCidrs, peer);
    }

    /** This config with another node canary; every other component as it is. */
    public KubernetesRuntimeConfig withNodeCanary(NodeCanary canary) {
        return new KubernetesRuntimeConfig(namespace, publisherImage, egressImage, sealCanaries, apiCanary,
                dnsAddress, dnsNamespace, dnsLabels, extraAllowedCidrs, extraDeniedCidrs, sealRounds, sealTimeout,
                sealDeadline, unitStartTimeout, initTimeout, agentRequestCpu, agentRequestMemory, canary, publish,
                agentAllowedCidrs, store);
    }

    /** The ranges the proxy pod may not reach, unless a deployment allows a narrower block inside one. */
    public static List<String> privateRanges() {
        return UnitPolicies.PRIVATE_RANGES;
    }

    /**
     * How long one run may hold the worker beyond its wall clock and the drain window: create waits for the proxy pod
     * (the start timeout), then for the unit pod (the start timeout, the seal deadline and the init timeout), and
     * salvage waits for a pod deadline that adds the start timeout, the seal deadline and the init timeout to the wall
     * clock.
     */
    public Duration unitHoldWindow() {
        return unitStartTimeout.multipliedBy(3).plus(sealDeadline.multipliedBy(2)).plus(initTimeout.multipliedBy(2));
    }

    /** How long the publisher pod may take in all: its start, its seal, and its work. */
    public Duration publishWindow() {
        return unitStartTimeout.plus(sealDeadline).plus(publish.timeout());
    }

    /**
     * {@code host:port}, as {@code spire-seal} parses a target. A bare address passes {@code requireText} and makes every
     * seal exit 2 (bad arguments), so it is refused here, before any unit.
     */
    private static void requireAddress(String value, String name) {
        requireText(value, name);
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            throw new IllegalArgumentException("the Kubernetes arm's " + name + " is " + value
                    + ", which is not host:port");
        }
        int port;
        try {
            port = Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("the Kubernetes arm's " + name + " is " + value
                    + ", whose port is not a number");
        }
        if (port < 1 || port > MAX_PORT) {
            throw new IllegalArgumentException("the Kubernetes arm's " + name + " is " + value
                    + ", whose port is outside 1 to " + MAX_PORT);
        }
    }

    /** A canary must be an IP literal: {@code spire-seal} refuses a host name, which could fail to resolve and pass. */
    private static void requireLiteralAddress(String value, String name) {
        requireAddress(value, name);
        String host = value.substring(0, value.lastIndexOf(':'));
        try {
            InetAddress.ofLiteral(host);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("the Kubernetes arm's " + name + " is " + value
                    + ", whose host is not an IP address; a seal canary must be one", e);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("the Kubernetes arm needs a " + name);
        }
    }
}
