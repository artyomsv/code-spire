package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The cluster self-check (M5-FR-38): before the run worker takes a run, it proves the cluster can hold review units.
 * In order: the server version, the worker's permissions, the run namespace's default-deny policy, the removal of an
 * earlier check's leftovers, a report of the class a build's disk gets ({@link SelfCheckStorage}, which refuses nothing), three probe pods that measure egress, the worker canary and ingress, and the removal of
 * this check's own objects, whatever happened. The per-unit seal stays the gate for every run; this check refuses a
 * cluster that would fail every one of them, or that holds too much power, before any is taken.
 *
 * <p>Two workers that start together each remove only objects older than {@link #leftoverAge}, longer than a check
 * can run, so neither removes the other's probes.
 */
public final class ClusterSelfCheck {

    /** The least age at which an earlier check's object is a leftover, whatever the timeouts are. */
    static final Duration MIN_LEFTOVER_AGE = Duration.ofMinutes(10);

    /** Added to twice a check's bound, for clock skew between the worker and the API server's creation stamps. */
    static final Duration LEFTOVER_MARGIN = Duration.ofSeconds(60);

    static final String CHECK_ID_FIELD = "selfCheckId";
    static final String OBJECT_FIELD = "selfCheckObject";
    static final String ANSWER_FIELD = "apiServerAnswer";

    private static final Logger LOG = LoggerFactory.getLogger(ClusterSelfCheck.class);

    private static final int ID_BYTES = 4;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** The worker as the probes see it: its canary ({@code ip:port}), and its namespace and pod labels. */
    public record Worker(String canary, String namespace, Map<String, String> podLabels) {

        public Worker {
            Objects.requireNonNull(canary, "canary");
            Objects.requireNonNull(namespace, "namespace");
            podLabels = podLabels == null ? Map.of() : Map.copyOf(podLabels);
            if (podLabels.isEmpty()) {
                throw new IllegalArgumentException("the worker's pod labels are empty; the self-check would allow "
                        + "every pod of namespace " + namespace + " instead of the worker's");
            }
            int colon = canary.lastIndexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("the worker canary " + canary + " is not ip:port");
            }
            InetAddress.ofLiteral(canary.substring(0, colon));
            Integer.parseInt(canary.substring(colon + 1));
        }

        int canaryPort() {
            return Integer.parseInt(canary.substring(canary.lastIndexOf(':') + 1));
        }
    }

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final Clock clock;

    public ClusterSelfCheck(KubernetesClient client, KubernetesRuntimeConfig config) {
        this(client, config, Clock.systemUTC());
    }

    ClusterSelfCheck(KubernetesClient client, KubernetesRuntimeConfig config, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Returns when the cluster is fit; throws {@link ClusterNotFitException} naming why it is not. */
    public void verify(Worker worker) {
        Objects.requireNonNull(worker, "worker");
        try {
            new SelfCheckAccess(client, config.namespace()).verify();
            afterAccess(worker);
        } catch (ClusterNotFitException notFit) {
            throw notFit;
        } catch (RuntimeException failed) {
            throw ClusterNotFitException.unfinished("the self-check did not finish", failed);
        }
    }

    /** What follows the access check: an earlier check's leftovers go, the storage class is reported, the probes run. */
    void afterAccess(Worker worker) {
        removeLeftovers();
        new SelfCheckStorage(client, config).report(newId());
        probeOnce(worker);
    }

    /** One run of the probes under a new id; its objects are removed whether it passed or not. */
    void probeOnce(Worker worker) {
        String id = newId();
        try (MDC.MDCCloseable field = MDC.putCloseable(CHECK_ID_FIELD, id)) {
            try {
                new SelfCheckProbes(client, config).run(id, worker);
                LOG.info("the cluster self-check passed");
            } finally {
                removeCheck(id);
            }
        }
    }

    private static String newId() {
        return HexFormat.of().formatHex(randomBytes());
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[ID_BYTES];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /**
     * Older than any live check can be. One check's probes are bounded by the start timeout plus the seal deadline
     * ({@code SelfCheckProbes}); twice that plus {@link #LEFTOVER_MARGIN} leaves room for the pods' creation before the
     * probes' clock starts, and never less than {@link #MIN_LEFTOVER_AGE}. A fixed age would remove a sibling's live
     * probes once an operator raised either timeout past it.
     */
    static Duration leftoverAge(KubernetesRuntimeConfig config) {
        Duration derived = config.unitStartTimeout().plus(config.sealDeadline()).multipliedBy(2).plus(LEFTOVER_MARGIN);
        return derived.compareTo(MIN_LEFTOVER_AGE) > 0 ? derived : MIN_LEFTOVER_AGE;
    }

    /** Objects an earlier check left behind (a worker killed mid-check): those older than {@link #leftoverAge}. */
    void removeLeftovers() {
        Instant cutoff = clock.instant().minus(leftoverAge(config));
        remove(Map.of(UnitNames.ROLE_LABEL, SelfCheckManifests.ROLE), object -> isOlderThan(object, cutoff));
    }

    void removeCheck(String id) {
        remove(Map.of(SelfCheckManifests.CHECK_LABEL, id), object -> true);
    }

    /** Pods and policies first, the anchor last, so a removal that stops halfway leaves the anchor to find them by. */
    private void remove(Map<String, String> labels, Predicate<HasMetadata> which) {
        String namespace = config.namespace();
        List<HasMetadata> found = new ArrayList<>();
        try {
            found.addAll(client.pods().inNamespace(namespace).withLabels(labels).list().getItems());
            found.addAll(client.network().v1().networkPolicies().inNamespace(namespace).withLabels(labels).list()
                    .getItems());
            found.addAll(client.configMaps().inNamespace(namespace).withLabels(labels).list().getItems());
            found.addAll(client.persistentVolumeClaims().inNamespace(namespace).withLabels(labels).list().getItems());
        } catch (KubernetesClientException refused) {
            warn("could not list the self-check's objects", namespace, refused);
        }
        for (HasMetadata object : found) {
            if (which.test(object)) {
                delete(object);
            }
        }
    }

    private void delete(HasMetadata object) {
        String name = object.getKind() + "/" + object.getMetadata().getName();
        try {
            client.resource(object).delete();
        } catch (KubernetesClientException refused) {
            warn("could not remove a self-check object; the next start removes it", name, refused);
        }
    }

    /** An object with no readable creation time is kept: removing what cannot be aged could remove a live probe. */
    private static boolean isOlderThan(HasMetadata object, Instant cutoff) {
        String created = object.getMetadata().getCreationTimestamp();
        if (created == null) {
            return false;
        }
        try {
            return Instant.parse(created).isBefore(cutoff);
        } catch (DateTimeParseException unreadable) {
            return false;
        }
    }

    /** A failed removal never replaces the check's own outcome; the next start removes what is left. */
    private static void warn(String message, String object, KubernetesClientException refused) {
        try (MDC.MDCCloseable field = MDC.putCloseable(OBJECT_FIELD, object);
                MDC.MDCCloseable answer = MDC.putCloseable(ANSWER_FIELD, ApiServerFault.describe(refused))) {
            LOG.warn(message);
        }
    }
}
