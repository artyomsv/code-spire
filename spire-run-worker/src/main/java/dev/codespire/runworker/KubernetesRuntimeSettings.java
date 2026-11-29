package dev.codespire.runworker;

import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Kubernetes arm's settings, read from configuration and from the worker's own pod (M5). A composition root beside
 * {@link WorkerRuntimes}: it is read only when {@code spire.run.runtime} is {@code kubernetes}, and every value it
 * refuses is a startup refusal that names its variable.
 *
 * <p>The seal's canary is the worker's own pod IP on the canary port, which {@link SealCanaryListener} listens on. The
 * unit pod's second canary is the API service address from the variables Kubernetes sets in every pod. The DNS
 * control is the first nameserver of the worker's resolv.conf: unit pods use the same cluster DNS.
 */
@ApplicationScoped
public class KubernetesRuntimeSettings {

    static final String NAMESPACE_VARIABLE = "SPIRE_RUN_K8S_NAMESPACE";
    static final String OWN_NAMESPACE_VARIABLE = "SPIRE_RUN_POD_NAMESPACE";
    static final String POD_IP_VARIABLE = "SPIRE_RUN_POD_IP";
    static final String EXTRA_CIDRS_VARIABLE = "SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS";
    static final String DENIED_CIDRS_VARIABLE = "SPIRE_RUN_K8S_EGRESS_DENIED_CIDRS";
    static final String CANARIES_VARIABLE = "SPIRE_RUN_K8S_SEAL_CANARIES";
    static final String DNS_LABELS_VARIABLE = "SPIRE_RUN_K8S_DNS_LABELS";
    static final String API_HOST_VARIABLE = "KUBERNETES_SERVICE_HOST";
    static final String API_PORT_VARIABLE = "KUBERNETES_SERVICE_PORT";
    static final String PUBLISHER_IMAGE_VARIABLE = "SPIRE_PUBLISHER_IMAGE";
    static final String EGRESS_IMAGE_VARIABLE = "SPIRE_RUN_EGRESS_IMAGE";
    static final String SEAL_ROUNDS_VARIABLE = "SPIRE_RUN_K8S_SEAL_ROUNDS";
    static final String SEAL_TIMEOUT_VARIABLE = "SPIRE_RUN_K8S_SEAL_TIMEOUT";
    static final String SEAL_DEADLINE_VARIABLE = "SPIRE_RUN_K8S_SEAL_DEADLINE";
    static final String CANARY_PORT_VARIABLE = "SPIRE_RUN_K8S_SEAL_CANARY_PORT";

    private static final Path RESOLV_CONF = Path.of("/etc/resolv.conf");
    private static final int DNS_PORT = 53;
    private static final String LATEST = "latest";
    private static final int MAX_PORT = 65_535;
    private static final long NANOS_PER_MILLI = 1_000_000L;

    @ConfigProperty(name = "spire.run.k8s.namespace")
    Optional<String> namespace;

    @ConfigProperty(name = "spire.run.k8s.own-namespace")
    Optional<String> ownNamespace;

    @ConfigProperty(name = "spire.run.k8s.pod-ip")
    Optional<String> podIp;

    @ConfigProperty(name = "spire.run.k8s.seal.canary-port")
    int canaryPort;

    @ConfigProperty(name = "spire.run.k8s.seal.canaries")
    Optional<List<String>> extraCanaries;

    @ConfigProperty(name = "spire.run.k8s.seal.rounds")
    int sealRounds;

    @ConfigProperty(name = "spire.run.k8s.seal.timeout")
    Duration sealTimeout;

    @ConfigProperty(name = "spire.run.k8s.seal.deadline")
    Duration sealDeadline;

    @ConfigProperty(name = "spire.run.k8s.egress.extra-cidrs")
    Optional<List<String>> extraCidrs;

    @ConfigProperty(name = "spire.run.k8s.egress.denied-cidrs")
    Optional<List<String>> deniedCidrs;

    @ConfigProperty(name = "spire.run.k8s.dns.namespace")
    String dnsNamespace;

    @ConfigProperty(name = "spire.run.k8s.dns.labels")
    Optional<String> dnsLabels;

    @ConfigProperty(name = "spire.run.k8s.unit-start-timeout")
    Duration unitStartTimeout;

    @ConfigProperty(name = "spire.run.k8s.init-timeout")
    Duration initTimeout;

    @ConfigProperty(name = "spire.run.k8s.request-cpu")
    String requestCpu;

    @ConfigProperty(name = "spire.run.k8s.request-memory")
    String requestMemory;

    @ConfigProperty(name = "spire.run.publisher-image")
    String publisherImage;

    @ConfigProperty(name = "spire.run.egress.image")
    String egressImage;

    @ConfigProperty(name = "spire.run.credential-proxy.mode")
    CredentialProxyMode credentialProxyMode;

    @ConfigProperty(name = "spire.run.credential-proxy.image")
    String modelProxyImage;

    /** The arm's configuration, from this worker's pod. Throws when a value is missing or refused. */
    public KubernetesRuntimeConfig config() {
        return config(System.getenv(), readResolvConf());
    }

    KubernetesRuntimeConfig config(Map<String, String> environment, String resolvConf) {
        String runNamespace = required(namespace.orElse(null), NAMESPACE_VARIABLE);
        String workerNamespace = required(ownNamespace.orElse(null), OWN_NAMESPACE_VARIABLE);
        if (runNamespace.equals(workerNamespace)) {
            // M5-FR-37: the run namespace's policies are default-deny and its units are untrusted; the worker's own
            // namespace holds the credentials they must never reach.
            throw new IllegalStateException(NAMESPACE_VARIABLE + " is " + runNamespace + ", the run worker's own"
                    + " namespace (" + OWN_NAMESPACE_VARIABLE + "). Run units need a namespace of their own.");
        }
        requirePinnedImages();
        // MUTATION requireSealBounds();
        List<String> allowed = extraCidrs.orElse(List.of());
        AllowedCidrs.requireNarrow(allowed, KubernetesRuntimeConfig.privateRanges(), EXTRA_CIDRS_VARIABLE);
        List<String> denied = deniedCidrs.orElse(List.of());
        AllowedCidrs.requireWellFormed(denied, DENIED_CIDRS_VARIABLE);
        return new KubernetesRuntimeConfig(runNamespace, publisherImage, egressImage, sealCanaries(),
                apiCanary(environment), dnsAddress(resolvConf), dnsNamespace, labels(), allowed,
                denied, sealRounds, sealTimeout, sealDeadline, unitStartTimeout, initTimeout,
                requestCpu, requestMemory);
    }

    /**
     * {@code spire-seal} refuses these with exit 2, which a unit reads as a runtime fault after its anchor, Secrets
     * and pods exist. Refused here instead, at startup, naming the variable. The pod renders the timeout in whole
     * milliseconds and the deadline in whole seconds, so a value it would cut is refused too.
     */
    private void requireSealBounds() {
        if (sealRounds < 1) {
            throw new IllegalStateException(SEAL_ROUNDS_VARIABLE + " is " + sealRounds + "; it must be at least 1.");
        }
        long timeoutMillis = sealTimeout.toMillis();
        if (timeoutMillis < 1 || timeoutMillis > Integer.MAX_VALUE || sealTimeout.getNano() % NANOS_PER_MILLI != 0) {
            throw new IllegalStateException(SEAL_TIMEOUT_VARIABLE + " is " + sealTimeout + "; it must be a whole"
                    + " number of milliseconds between 1 ms and " + Integer.MAX_VALUE + " ms.");
        }
        if (sealDeadline.toSeconds() < 1 || sealDeadline.getNano() != 0) {
            throw new IllegalStateException(SEAL_DEADLINE_VARIABLE + " is " + sealDeadline + "; it must be a whole"
                    + " number of seconds, at least 1 s.");
        }
        if (canaryPort < 1 || canaryPort > MAX_PORT) {
            throw new IllegalStateException(CANARY_PORT_VARIABLE + " is " + canaryPort + "; it must be a port"
                    + " between 1 and " + MAX_PORT + ".");
        }
    }

    /** The worker's own listener first, then the deployment's extra targets. */
    private List<String> sealCanaries() {
        List<String> canaries = new ArrayList<>();
        canaries.add(required(podIp.orElse(null), POD_IP_VARIABLE) + ":" + canaryPort);
        for (String canary : extraCanaries.orElse(List.of())) {
            canaries.add(requireLiteralCanary(canary.strip()));
        }
        return canaries;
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

    private static String apiCanary(Map<String, String> environment) {
        String host = environment.get(API_HOST_VARIABLE);
        String port = environment.get(API_PORT_VARIABLE);
        if (host == null || host.isBlank() || port == null || port.isBlank()) {
            throw new IllegalStateException(API_HOST_VARIABLE + " and " + API_PORT_VARIABLE + " are not set, so the"
                    + " unit pod's API canary has no address. The run worker must run in a pod of the cluster it"
                    + " places units on.");
        }
        return host.strip() + ":" + port.strip();
    }

    /** The first nameserver of resolv.conf, on the DNS port. */
    static String dnsAddress(String resolvConf) {
        for (String line : resolvConf.split("\n")) {
            String[] words = line.strip().split("\\s+");
            if (words.length >= 2 && words[0].equals("nameserver")) {
                return words[1] + ":" + DNS_PORT;
            }
        }
        throw new IllegalStateException(RESOLV_CONF + " names no nameserver, so the seal's DNS control has no"
                + " address. The run worker must run in a pod that uses the cluster's DNS.");
    }

    /** {@code key=value} pairs, comma separated. */
    private Map<String, String> labels() {
        Map<String, String> labels = new LinkedHashMap<>();
        for (String pair : dnsLabels.orElse("").split(",")) {
            if (pair.isBlank()) {
                continue;
            }
            int equals = pair.indexOf('=');
            if (equals <= 0 || equals == pair.length() - 1) {
                throw new IllegalStateException(DNS_LABELS_VARIABLE + " holds " + pair.strip() + ", which is not"
                        + " key=value. Name the cluster DNS pods' labels, such as k8s-app=kube-dns.");
            }
            labels.put(pair.substring(0, equals).strip(), pair.substring(equals + 1).strip());
        }
        return labels;
    }

    /**
     * The arm reads each unit image from its registry and pins it by digest, so a floating tag is refused when a run
     * starts. Refused here instead, at startup, naming the variable that holds it.
     */
    private void requirePinnedImages() {
        requirePinned(publisherImage, PUBLISHER_IMAGE_VARIABLE);
        requirePinned(egressImage, EGRESS_IMAGE_VARIABLE);
        if (credentialProxyMode != CredentialProxyMode.OFF) {
            requirePinned(modelProxyImage, ModelProxyImageCheck.VARIABLE);
        }
    }

    static void requirePinned(String image, String variable) {
        if (image == null || image.isBlank()) {
            throw new IllegalStateException(variable + " is not set; name an image with a version tag or a digest.");
        }
        if (image.contains("@sha256:")) {
            return;
        }
        int slash = image.lastIndexOf('/');
        int colon = image.lastIndexOf(':');
        // A colon before the last slash is a registry port, not a tag.
        String tag = colon > slash ? image.substring(colon + 1) : "";
        if (tag.isEmpty() || tag.equals(LATEST)) {
            throw new IllegalStateException(variable + " is " + image + ", which has no version: on this runtime a"
                    + " unit image needs a version tag or a digest, never latest or no tag.");
        }
    }

    private static String required(String value, String variable) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(variable + " is not set; it is required when SPIRE_RUN_RUNTIME is"
                    + " kubernetes.");
        }
        return value.strip();
    }

    private static String readResolvConf() {
        try {
            return Files.readString(RESOLV_CONF);
        } catch (IOException e) {
            throw new UncheckedIOException("the run worker could not read " + RESOLV_CONF
                    + " for the cluster DNS address", e);
        }
    }
}
