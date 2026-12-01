package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The Kubernetes arm of {@link SignInRuntime} (M5 slice 5): one sign-in as one pod ({@link SignInPod}) and its
 * policy, owned by the pod. The pod's name is the claim: a second create for the same sign-in is refused by the API
 * server. The result never travels in plain text: the courier seals it to a key pair made here for this sign-in, and
 * the private key lives in this process's memory only, so a restarted worker opens nothing.
 */
public final class KubernetesSignInRuntime implements SignInRuntime {

    static final Duration CANCEL_GRACE = Duration.ofSeconds(5);

    static final Duration DESTROY_WAIT = Duration.ofSeconds(30);

    private static final int HTTP_CONFLICT = 409;

    private static final Set<String> ALIVE_PHASES = Set.of("Pending", "Running");

    private static final Logger LOG = LoggerFactory.getLogger(KubernetesSignInRuntime.class);

    private static final String POD_FIELD = "signInPod";

    private static final String ANSWER_FIELD = "apiAnswer";

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final Clock clock;

    private final SignInWatch watch;

    private final SignInFollower follower;

    /** One private key per live sign-in, by unit id; nowhere else. */
    private final Map<String, PrivateKey> keys = new ConcurrentHashMap<>();

    public KubernetesSignInRuntime(KubernetesClient client, KubernetesRuntimeConfig config) {
        this(client, config, Clock.systemUTC());
    }

    KubernetesSignInRuntime(KubernetesClient client, KubernetesRuntimeConfig config, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.watch = new SignInWatch(client, config.namespace());
        this.follower = new SignInFollower(client, config.namespace());
    }

    @Override
    public RuntimeType type() {
        return RuntimeType.KUBERNETES;
    }

    /**
     * Creates the pod, then its policy (until then the namespace's default-deny holds it closed), and returns once the
     * sign-in command runs. Any failure after the pod exists removes the pod and the policy before it is thrown.
     */
    @Override
    public Handle start(SignInUnitSpec spec, Consumer<String> lines) {
        SignInPod.refusal(spec).ifPresent(reason -> {
            throw new UnsupportedOperationException(reason);
        });
        KeyPair pair = SealedEnvelope.newKeyPair();
        Pod created = createPod(spec, pair);
        String unitId = spec.unitId();
        try {
            createPolicy(unitId, created);
            watch.awaitSignIn(created.getMetadata().getName(), startLimit(spec, config));
        } catch (RuntimeException failed) {
            throw afterFailedStart(unitId, failed);
        }
        keys.put(unitId, pair.getPrivate());
        follower.follow(unitId, lines);
        return handleOf(unitId);
    }

    @Override
    public Exit awaitExit(Handle handle, Duration within) {
        return watch.awaitExit(SignInNames.pod(handle.unitId()), within);
    }

    /** Opened in memory with this sign-in's key; with no key in this process (a restarted worker), empty. */
    @Override
    public Optional<byte[]> result(Handle handle, String resultPath) {
        PrivateKey key = keys.get(handle.unitId());
        if (key == null) {
            return Optional.empty();
        }
        return watch.courierLine(SignInNames.pod(handle.unitId())).flatMap(line -> SealedEnvelope.open(line, key));
    }

    /** Deletes the pod; a pod that is already gone is the outcome asked for. */
    @Override
    public void cancel(Handle handle) {
        String name = SignInNames.pod(handle.unitId());
        try {
            pods().withName(name).withGracePeriod(CANCEL_GRACE.toSeconds()).delete();
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not cancel the sign-in pod " + name, refused);
        }
    }

    /** True only once a read of the pod answered that it is gone. */
    @Override
    public boolean destroy(Handle handle) {
        String unitId = handle.unitId();
        follower.stop(unitId);
        keys.remove(unitId);
        boolean interrupted = Thread.interrupted();
        try {
            remove(unitId);
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public Optional<Handle> find(String unitId) {
        List<Pod> pods = list(() -> pods().withLabel(SignInNames.SIGN_IN_LABEL, UnitNames.digest(unitId)).list(),
                "could not look for the sign-in pod of " + unitId);
        return pods.stream().filter(pod -> unitId.equals(idOf(pod))).findFirst().map(pod -> handleOf(unitId));
    }

    /** Sign-in pods created before {@code olderThan} ago, named as their id annotation says. */
    @Override
    public List<Handle> discover(Duration olderThan) {
        Instant cutoff = clock.instant().minus(olderThan);
        List<Pod> pods = list(() -> pods().withLabel(UnitNames.ROLE_LABEL, SignInNames.ROLE).list(),
                "could not list the sign-in pods");
        return pods.stream()
                .filter(pod -> idOf(pod) != null && SignInNames.pod(idOf(pod)).equals(pod.getMetadata().getName()))
                .filter(pod -> isOlderThan(pod, cutoff))
                .map(pod -> handleOf(idOf(pod)))
                .toList();
    }

    /** The smaller of the image pull and seal bound, and the person's wall clock. */
    static Duration startLimit(SignInUnitSpec spec, KubernetesRuntimeConfig config) {
        Duration start = config.unitStartTimeout().plus(config.sealDeadline());
        return start.compareTo(spec.wallClock()) < 0 ? start : spec.wallClock();
    }

    private Pod createPod(SignInUnitSpec spec, KeyPair pair) {
        Pod pod = SignInPod.of(spec, config, SealedEnvelope.encodePublicKey(pair.getPublic()));
        pod.getSpec().getInitContainers().removeIf(container -> SignInPod.SEAL.equals(container.getName()));
        try {
            return pods().resource(pod).create();
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HTTP_CONFLICT) {
                pods().withName(pod.getMetadata().getName()).withGracePeriod(0).delete();
                throw claimed(spec.unitId());
            }
            throw ApiServerFault.failed("could not create the sign-in pod " + pod.getMetadata().getName(), refused);
        }
    }

    /** The conflict is the proof the sign-in is held; the read only says whether its pod still lives. */
    private AlreadyClaimed claimed(String unitId) {
        boolean running;
        try {
            Pod existing = pods().withName(SignInNames.pod(unitId)).get();
            running = existing != null && existing.getStatus() != null
                    && ALIVE_PHASES.contains(existing.getStatus().getPhase());
        } catch (KubernetesClientException unreadable) {
            running = false;
        }
        return new AlreadyClaimed(handleOf(unitId), running);
    }

    /** Owned by the pod as it was created, by its uid, so the pod's deletion removes the policy too. */
    private void createPolicy(String unitId, Pod created) {
        OwnerReference owner = new OwnerReferenceBuilder()
                .withApiVersion("v1")
                .withKind("Pod")
                .withName(created.getMetadata().getName())
                .withUid(created.getMetadata().getUid())
                .withController(true)
                .build();
        client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(SignInPod.policy(unitId, config, owner)).create();
    }

    /**
     * Removes what the start made, then names the failure without fabric8's text. An interrupted start still removes:
     * fabric8's blocking calls fail at once on an interrupted thread, so the flag is cleared for the deletes.
     */
    private RuntimeCallFailedException afterFailedStart(String unitId, RuntimeException failed) {
        boolean interrupted = Thread.interrupted();
        try {
            remove(unitId);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        String name = SignInNames.pod(unitId);
        if (failed instanceof KubernetesClientException refused) {
            return ApiServerFault.failed("could not start the sign-in pod " + name, refused);
        }
        if (failed instanceof RuntimeCallFailedException named) {
            return named;
        }
        return new RuntimeCallFailedException("could not start the sign-in pod " + name + " ("
                + failed.getClass().getSimpleName() + ")");
    }

    /** The pod at once and its policy by name; a failed delete is logged, and the caller's read decides. */
    private void remove(String unitId) {
        String name = SignInNames.pod(unitId);
        try {
            pods().withName(name).withGracePeriod(0).delete();
        } catch (KubernetesClientException refused) {
            warn("could not delete a sign-in pod", name, refused);
        }
        try {
            client.network().v1().networkPolicies().inNamespace(config.namespace()).withName(name).delete();
        } catch (KubernetesClientException refused) {
            warn("could not delete a sign-in pod's policy; the pod's deletion removes it", name, refused);
        }
    }

    private static List<Pod> list(Supplier<PodList> read, String what) {
        try {
            return read.get().getItems();
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed(what, refused);
        }
    }

    private static String idOf(Pod pod) {
        Map<String, String> annotations = pod.getMetadata().getAnnotations();
        return annotations == null ? null : annotations.get(SignInNames.ID_ANNOTATION);
    }

    /** A pod with no readable creation time is kept: removing what cannot be aged could remove a live sign-in. */
    private static boolean isOlderThan(Pod pod, Instant cutoff) {
        String created = pod.getMetadata().getCreationTimestamp();
        if (created == null) {
            return false;
        }
        try {
            return Instant.parse(created).isBefore(cutoff);
        } catch (DateTimeParseException unreadable) {
            return false;
        }
    }

    private static Handle handleOf(String unitId) {
        return new Handle(unitId, SignInNames.pod(unitId));
    }

    private NonNamespaceOperation<Pod, PodList, PodResource> pods() {
        return client.pods().inNamespace(config.namespace());
    }

    private static void warn(String message, String pod, KubernetesClientException refused) {
        try (MDC.MDCCloseable name = MDC.putCloseable(POD_FIELD, pod);
                MDC.MDCCloseable answer = MDC.putCloseable(ANSWER_FIELD, ApiServerFault.describe(refused))) {
            LOG.warn(message);
        }
    }
}
