package dev.codespire.runworker;

import dev.codespire.runtime.k8s.KubernetesRuntimeConfig.NodeCanary;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The seal's settings on the Kubernetes arm: its canaries, its rounds and bounds, and whether it probes each pod's own
 * node. {@code spire-seal} refuses a bad value with exit 2, which a unit reads as a runtime fault after its anchor,
 * Secrets and pods exist; so every value is refused here instead, at startup, naming its variable.
 */
@ApplicationScoped
public class KubernetesSealSettings {

    static final String CANARIES_VARIABLE = "SPIRE_RUN_K8S_SEAL_CANARIES";
    static final String ROUNDS_VARIABLE = "SPIRE_RUN_K8S_SEAL_ROUNDS";
    static final String TIMEOUT_VARIABLE = "SPIRE_RUN_K8S_SEAL_TIMEOUT";
    static final String DEADLINE_VARIABLE = "SPIRE_RUN_K8S_SEAL_DEADLINE";
    static final String CANARY_PORT_VARIABLE = "SPIRE_RUN_K8S_SEAL_CANARY_PORT";
    static final String NODE_CANARY_VARIABLE = "SPIRE_RUN_K8S_SEAL_NODE_CANARY";

    private static final Logger LOG = Logger.getLogger(KubernetesSealSettings.class);
    private static final int MAX_PORT = 65_535;
    private static final long NANOS_PER_MILLI = 1_000_000L;

    @ConfigProperty(name = "spire.run.k8s.seal.canary-port")
    int canaryPort;

    @ConfigProperty(name = "spire.run.k8s.seal.canaries")
    Optional<List<String>> extraCanaries;

    @ConfigProperty(name = "spire.run.k8s.seal.rounds")
    int rounds;

    @ConfigProperty(name = "spire.run.k8s.seal.timeout")
    Duration timeout;

    @ConfigProperty(name = "spire.run.k8s.seal.deadline")
    Duration deadline;

    @ConfigProperty(name = "spire.run.k8s.seal.node-canary")
    String nodeCanary;

    /** Every bound {@code spire-seal} would refuse, and an unknown node canary. Throws naming the variable. */
    void requireValid() {
        if (rounds < 1) {
            throw new IllegalStateException(ROUNDS_VARIABLE + " is " + rounds + "; it must be at least 1.");
        }
        requireTimeout();
        // The pod renders the deadline in whole seconds, so a value it would cut is refused too.
        if (deadline.toSeconds() < 1 || deadline.getNano() != 0) {
            throw new IllegalStateException(DEADLINE_VARIABLE + " is " + deadline + "; it must be a whole"
                    + " number of seconds, at least 1 s.");
        }
        if (canaryPort < 1 || canaryPort > MAX_PORT) {
            throw new IllegalStateException(CANARY_PORT_VARIABLE + " is " + canaryPort + "; it must be a port"
                    + " between 1 and " + MAX_PORT + ".");
        }
        parsedNodeCanary();
    }

    /** The pod renders the timeout in whole milliseconds, so a value it would cut is refused. */
    private void requireTimeout() {
        long timeoutMillis = timeout.toMillis();
        if (timeoutMillis < 1 || timeoutMillis > Integer.MAX_VALUE || timeout.getNano() % NANOS_PER_MILLI != 0) {
            throw new IllegalStateException(TIMEOUT_VARIABLE + " is " + timeout + "; it must be a whole"
                    + " number of milliseconds between 1 ms and " + Integer.MAX_VALUE + " ms.");
        }
    }

    /** The worker's own listener on {@code podIp} first, then the deployment's extra targets. */
    List<String> canaries(String podIp) {
        List<String> canaries = new ArrayList<>();
        canaries.add(podIp + ":" + canaryPort);
        for (String canary : extraCanaries.orElse(List.of())) {
            canaries.add(requireLiteralCanary(canary.strip()));
        }
        return canaries;
    }

    int rounds() {
        return rounds;
    }

    Duration timeout() {
        return timeout;
    }

    Duration deadline() {
        return deadline;
    }

    /**
     * The node canary the arm is configured with. Called once, when the arm is built: {@code none} logs a warning
     * then, because the seal then trusts the worker's canary alone to be listening.
     */
    NodeCanary nodeCanary() {
        NodeCanary canary = parsedNodeCanary();
        if (canary == NodeCanary.NONE) {
            FieldedLog.warn(LOG, "The seal does not probe each pod's own node: on a cluster that enforces no network"
                    + " policy, a unit is sealed whenever the run worker's own canary is not listening",
                    Map.of("variable", NODE_CANARY_VARIABLE, "value", "none"));
        }
        return canary;
    }

    private NodeCanary parsedNodeCanary() {
        String value = nodeCanary == null ? "" : nodeCanary.strip().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "kubelet" -> NodeCanary.KUBELET;
            case "none" -> NodeCanary.NONE;
            default -> throw new IllegalStateException(NODE_CANARY_VARIABLE + " is " + nodeCanary + "; it must be"
                    + " kubelet (the default: each pod's seal also probes its own node) or none.");
        };
    }

    /** {@code spire-seal} takes only {@code ip:port} canaries: a host name could fail to resolve and read as blocked. */
    private static String requireLiteralCanary(String canary) {
        int colon = canary.lastIndexOf(':');
        boolean literal = colon > 0 && colon < canary.length() - 1
                && canary.substring(colon + 1).chars().allMatch(Character::isDigit);
        if (literal) {
            try {
                InetAddress.ofLiteral(canary.substring(0, colon));
            } catch (IllegalArgumentException notAnAddress) {
                literal = false;
            }
        }
        if (!literal) {
            throw new IllegalStateException(CANARIES_VARIABLE + " holds " + canary + ", which is not ip:port. A seal"
                    + " canary must be an IP address and a port, such as 192.0.2.10:80.");
        }
        return canary;
    }
}
