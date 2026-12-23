package dev.codespire.runworker;

import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import dev.codespire.runtime.k8s.StorePeer;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The way to a build store that is not on a public address: a block of addresses, or the pods of a store in the same
 * cluster. It opens a network and holds no key; which store is used comes from the orchestrator. Nothing set means that no
 * way is opened, which is right for a store on the internet.
 */
@ApplicationScoped
public class KubernetesStoreSettings {

    static final String CIDR_VARIABLE = "SPIRE_RUN_K8S_EGRESS_STORE_CIDR";
    static final String NAMESPACE_VARIABLE = "SPIRE_RUN_K8S_EGRESS_STORE_NAMESPACE";
    static final String LABELS_VARIABLE = "SPIRE_RUN_K8S_EGRESS_STORE_POD_LABELS";
    static final String PORT_VARIABLE = "SPIRE_RUN_K8S_EGRESS_STORE_PORT";

    /** A plain whole number. {@link StorePeer} checks its range. */
    private static final Pattern PORT = Pattern.compile("0|[1-9][0-9]{0,8}");

    private static final String SHAPES = "Set " + CIDR_VARIABLE + " and " + PORT_VARIABLE + ", or " + NAMESPACE_VARIABLE
            + ", " + LABELS_VARIABLE + " and " + PORT_VARIABLE + ".";

    @ConfigProperty(name = "spire.run.k8s.egress.store.cidr")
    Optional<String> cidr = Optional.empty();

    @ConfigProperty(name = "spire.run.k8s.egress.store.namespace")
    Optional<String> namespace = Optional.empty();

    @ConfigProperty(name = "spire.run.k8s.egress.store.pod-labels")
    Optional<String> podLabels = Optional.empty();

    @ConfigProperty(name = "spire.run.k8s.egress.store.port")
    Optional<String> port = Optional.empty();

    /**
     * Null when nothing is set. Throws, naming the variables, when half of a shape is set, or both, or a value that the
     * API server or this worker would refuse. The chart refuses the same (_run-store.tpl): change both together.
     */
    StorePeer peer() {
        if (cidr.isEmpty() && namespace.isEmpty() && podLabels.isEmpty() && port.isEmpty()) {
            return null;
        }
        Map<String, String> labels = KubernetesRuntimeSettings.labels(podLabels.orElse(""), LABELS_VARIABLE,
                "the labels of the build store's pods, such as app=TEST-store");
        LabelSyntax.requireLabels(labels, LABELS_VARIABLE);
        try {
            StorePeer peer = new StorePeer(cidr.map(String::strip).orElse(null), namespace.map(String::strip).orElse(null),
                    labels, portNumber());
            if (peer.cidr() != null) {
                AllowedCidrs.requireNarrow(List.of(peer.cidr()), KubernetesRuntimeConfig.privateRanges(), CIDR_VARIABLE);
            } else {
                LabelSyntax.requireNamespace(peer.namespace(), NAMESPACE_VARIABLE);
            }
            return peer;
        } catch (IllegalArgumentException wrongShape) {
            throw new IllegalStateException(wrongShape.getMessage() + ". " + SHAPES, wrongShape);
        }
    }

    /** 0, which {@link StorePeer} refuses, when no port is set. */
    private int portNumber() {
        String text = port.map(String::strip).orElse("0");
        if (!PORT.matcher(text).matches()) {
            throw new IllegalStateException(PORT_VARIABLE + " is " + text + ", which is not a whole number from 1 to 65535.");
        }
        return Integer.parseInt(text);
    }
}
