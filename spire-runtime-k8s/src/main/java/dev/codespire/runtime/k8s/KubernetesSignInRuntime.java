package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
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

    static final String START_WINDOW_SPENT = SignInStartFailed.START_WINDOW_SPENT;

    private static final Set<String> ALIVE_PHASES = Set.of("Pending", "Running");

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final Clock clock;

    private final SignInWatch watch;

    private final SignInFollower follower;

    private final SignInStartCleanup cleanup;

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
        this.cleanup = new SignInStartCleanup(client, config.namespace());
    }

    @Override
    public RuntimeType type() {
        return RuntimeType.KUBERNETES;
    }

    /**
     * Creates the pod, then its policy (until then the namespace's default-deny holds it closed), and returns once the
     * sign-in command runs and its log is followed. Any failure after the pod exists removes the pod and the policy
     * this start created, by uid, before it is thrown, as {@link SignInStartFailed} while the pod was this start's.
     * Steps are reported from the create on. The start limit counts from this call, so the key pair and the creates
     * spend it too.
     */
    @Override
    public Handle start(SignInUnitSpec spec, Consumer<String> lines, Consumer<SignInStep> steps) {
        SignInPod.refusal(spec).ifPresent(reason -> {
            throw new UnsupportedOperationException(reason);
        });
        Instant deadline = clock.instant().plus(startLimit(spec, config));
        KeyPair pair = SealedEnvelope.newKeyPair();
        Pod created = createPod(spec, pair);
        String unitId = spec.unitId();
        SignInSteps reported = new SignInSteps(steps);
        NetworkPolicy policy = null;
        try {
            reported.report(SignInStep.UNIT_CREATED);
            policy = createPolicy(unitId, created);
            watch.awaitSignIn(created, remainingUntil(deadline, created), reported);
            follower.follow(unitId, lines);
        } catch (RuntimeException failed) {
            throw afterFailedStart(new SignInStartCleanup.Made(created, policy), failed);
        }
        keys.put(unitId, pair.getPrivate());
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
        return key == null ? Optional.empty()
                : watch.courierLine(SignInNames.pod(handle.unitId())).flatMap(line -> SealedEnvelope.open(line, key));
    }

    @Override
    public Duration endWindow() {
        return SignInWatch.COURIER_WAIT.plus(DESTROY_WAIT);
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
        boolean interrupted = Thread.interrupted();
        try {
            removeNow(handle);
            return watch.awaitGone(SignInNames.pod(handle.unitId()), DESTROY_WAIT);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Deletes the pod and its policy with no grace and drops the key and the log reader; waits for nothing. */
    @Override
    public void removeNow(Handle handle) {
        follower.stop(handle.unitId());
        keys.remove(handle.unitId());
        cleanup.removeOwned(SignInNames.pod(handle.unitId()));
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

    /**
     * The smallest of the image pull and seal bound, the time the caller gives the start (a code shown later is
     * discarded), and the person's wall clock.
     */
    static Duration startLimit(SignInUnitSpec spec, KubernetesRuntimeConfig config) {
        Duration start = config.unitStartTimeout().plus(config.sealDeadline());
        Duration limit = start.compareTo(spec.startWithin()) < 0 ? start : spec.startWithin();
        return limit.compareTo(spec.wallClock()) < 0 ? limit : spec.wallClock();
    }

    /** What is left of the start limit; none left is a named failure, so the caller's cleanup runs. */
    private Duration remainingUntil(Instant deadline, Pod created) {
        Duration left = Duration.between(clock.instant(), deadline);
        if (left.isNegative() || left.isZero()) {
            throw new SignInStartFailed(START_WINDOW_SPENT, START_WINDOW_SPENT + ": creating the sign-in pod "
                    + created.getMetadata().getName() + " used the whole start limit");
        }
        return left;
    }

    private Pod createPod(SignInUnitSpec spec, KeyPair pair) {
        Pod pod = SignInPod.of(spec, config, SealedEnvelope.encodePublicKey(pair.getPublic()));
        try {
            return pods().resource(pod).create();
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HTTP_CONFLICT) {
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
    private NetworkPolicy createPolicy(String unitId, Pod created) {
        OwnerReference owner = new OwnerReferenceBuilder().withApiVersion("v1").withKind("Pod").withController(true)
                .withName(created.getMetadata().getName()).withUid(created.getMetadata().getUid()).build();
        return client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(SignInPod.policy(unitId, config, owner)).create();
    }

    /**
     * Removes what the start made, and only that, then names the failure without fabric8's text: an owned failure
     * with its reason, any other as {@code sign_in_unit_failed}. A pod that stopped being this start's is a plain
     * fault, because the sign-in may now be another start's.
     */
    private RuntimeException afterFailedStart(SignInStartCleanup.Made made, RuntimeException failed) {
        cleanup.remove(made);
        if (failed instanceof SignInStartFailed owned) {
            return owned;
        }
        if (failed instanceof SignInWatch.Unowned unowned) {
            return new RuntimeCallFailedException(unowned.getMessage());
        }
        String podName = made.pod().getMetadata().getName();
        return new SignInStartFailed(SignInStartFailed.UNIT_FAILED, detailOf(podName, failed));
    }

    private static String detailOf(String podName, RuntimeException failed) {
        if (failed instanceof KubernetesClientException refused) {
            return ApiServerFault.failed("could not start the sign-in pod " + podName, refused).getMessage();
        }
        if (failed instanceof RuntimeCallFailedException named) {
            return named.getMessage();
        }
        return "could not start the sign-in pod " + podName + " (" + failed.getClass().getSimpleName() + ")";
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
}
