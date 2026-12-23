package dev.codespire.runtime.k8s;

import java.util.Map;

/**
 * Where a build store is that a pod cannot reach as a public address on port 443 or 80: a block of addresses, or the pods
 * of a store in the same cluster. A network plugin decides on the pod that answers and not on a Service's address, so a
 * store in the cluster needs its pods, and {@code port} is then the port of the pod.
 *
 * @param cidr      a block of IPv4 addresses, or null when the store is pods
 * @param namespace the namespace of the store's pods, or null when the store is a block
 * @param podLabels the labels of those pods; empty when the store is a block
 */
public record StorePeer(String cidr, String namespace, Map<String, String> podLabels, int port) {

    private static final int MAX_PORT = 65_535;

    public StorePeer {
        podLabels = podLabels == null ? Map.of() : Map.copyOf(podLabels);
        boolean isBlock = cidr != null && !cidr.isBlank();
        boolean isPods = namespace != null && !namespace.isBlank();
        if (isBlock == isPods) {
            throw new IllegalArgumentException("a build store is a block of addresses or the pods of a namespace, one of the two");
        }
        // A namespace alone would open every pod in it.
        if (isPods == podLabels.isEmpty()) {
            throw new IllegalArgumentException("a build store in a namespace needs the labels of its pods, and a block has none");
        }
        if (port < 1 || port > MAX_PORT) {
            throw new IllegalArgumentException("the build store's port is " + port + ", outside 1 to " + MAX_PORT);
        }
    }

    public static StorePeer block(String cidr, int port) {
        return new StorePeer(cidr, null, Map.of(), port);
    }

    public static StorePeer pods(String namespace, Map<String, String> podLabels, int port) {
        return new StorePeer(null, namespace, podLabels, port);
    }

    boolean isBlock() {
        return cidr != null;
    }
}
