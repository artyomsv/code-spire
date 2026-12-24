package dev.codespire.runworker;

import dev.codespire.objectstore.HostLookup;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * Where a reader of a finished build gets it: a check, a build that continues it, and its publisher. Each asks once, when it
 * is the only user of that build, and then reads from the one place. What it returns are secrets: they are registered for
 * the log before, and they go into the created containers only, never into a saved unit.
 */
@ApplicationScoped
public class StoredReads {

    private static final Logger LOG = Logger.getLogger(StoredReads.class);

    /** Where a clone and the other readers put what they read: their own scratch. */
    static final String CHECKPOINT_PATH = "/tmp/spire-checkpoint";
    static final String HANDOFF_PATH = "/tmp/spire-handoff";

    static final String BUDGET = "SPIRE_STORE_BUDGET_SECONDS";

    /** Less than an init container may take (300 s), so a silent store is named as the reason. */
    private static final Duration CLONE_BUDGET = Duration.ofSeconds(240);
    private static final Duration CHECK_BUDGET = Duration.ofSeconds(600);
    private static final Duration PUBLISHER_BUDGET = Duration.ofSeconds(120);
    /** Beside the time limit of a check: its pod needs time to start. */
    private static final Duration CHECK_START = Duration.ofMinutes(5);
    private static final Duration LEAST = Duration.ofSeconds(1);

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    @Inject
    StoredBuilds stored;

    @Inject
    RunRuntime runtime;

    /** Not final: a test answers for a name. */
    StoreAddressCheck addresses = new StoreAddressCheck(HostLookup.SYSTEM);

    /**
     * How a link is used.
     *
     * @param life   how long it is good, from now to the last moment when a container may use it
     * @param budget how long the container may read
     */
    record Use(Duration life, Duration budget) {
    }

    /** What rebuilds the checkpoint for a check; empty when that reads the disk. The budget ends well before the check does. */
    Optional<Map<String, String>> forCheck(String heldRunId, Duration limit) {
        return forReader(heldRunId, new Use(limit.plus(CHECK_START), atMost(CHECK_BUDGET, limit.dividedBy(2))));
    }

    /** What the publisher of a permit gets; empty when it reads the disk. */
    Optional<Map<String, String>> forPublisher(String heldRunId, Instant permitEnd) {
        Duration left = Duration.between(Instant.now(), permitEnd);
        Duration open = left.isNegative() ? Duration.ZERO : left;
        return forReader(heldRunId, new Use(open.plus(runtime.publishWindow()).plus(LEAST),
                atMost(PUBLISHER_BUDGET, open.dividedBy(2))));
    }

    /**
     * The unit to create for a saved one: itself, unless its clone starts from another build that is read from a store. Then
     * the clone mounts no disk of that build, and gets a link and an address, because it can look up no name.
     */
    RunUnitSpec started(RunUnitSpec unit) {
        Optional<String> previous = unit.init().mounts().stream().map(Mount::run).filter(run -> run != null).findFirst();
        if (previous.isEmpty()) {
            return unit;
        }
        Optional<Map<String, String>> store =
                forReader(previous.orElseThrow(), new Use(runtime.unitHoldWindow().plus(LEAST), CLONE_BUDGET));
        if (store.isEmpty()) {
            return unit;
        }
        try {
            return withStore(unit, store.orElseThrow());
        } catch (RuntimeException failure) {
            throw notMade(previous.orElseThrow(), failure);
        }
    }

    private RunUnitSpec withStore(RunUnitSpec unit, Map<String, String> store) {
        ContainerSpec init = unit.init();
        Map<String, String> environment = new HashMap<>(init.environment());
        environment.putAll(store);
        environment.put("SPIRE_CHECKPOINT_DIR", CHECKPOINT_PATH);
        environment.put(StoreLink.ADDRESS, addresses.addressFor(URI.create(store.get(StoreLink.VARIABLE))).getHostAddress());
        List<Mount> own = init.mounts().stream().filter(mount -> mount.run() == null).toList();
        ContainerSpec clone = new ContainerSpec(init.image(), init.argv(), environment, own, init.entrypoint());
        Set<String> hosts = new HashSet<>(unit.fetchHosts());
        if (!hosts.isEmpty()) { // None means that the forge has no usable host, and the arm must still see that.
            hosts.add(StoreLink.of(clone).orElseThrow().target());
        }
        return unit.withInit(clone).withFetchHosts(hosts);
    }

    /**
     * What a reader gets beside its own environment, or empty when it reads the disk.
     *
     * @throws UnitNotStartedException when the store has the build and no link could be made; it names no address
     */
    private Optional<Map<String, String>> forReader(String heldRunId, Use use) {
        if (!isReadFromStore(heldRunId)) {
            return Optional.empty();
        }
        try {
            HeldObject object = objects.find(heldRunId).orElseThrow();
            SignedLink link = calls.readLink(object.storeId(), object.name(), use.life());
            Map<String, String> environment = Map.of(StoreLink.VARIABLE, link.uri().toString(),
                    StoreSecrets.KEY, object.dataKey(), StoreSecrets.RUN, object.runId(),
                    BUDGET, Long.toString(use.budget().toSeconds()));
            StoreSecrets.register(heldRunId, environment);
            return Optional.of(environment);
        } catch (RuntimeException failure) {
            throw notMade(heldRunId, failure);
        }
    }

    /**
     * The store, when it says that it has the whole build. Else the disk when that can be read. Else the store again: its
     * container then says whether the build is gone or the store is only silent. An arm that keeps every disk needs no store.
     *
     * <p>Over plain {@code http} the disk comes first: until it is freed, nobody has opened the object, and somebody on the
     * way may have replaced it with one of the same size ({@link StoredBuilds#mayReplaceTheDisk}).
     */
    private boolean isReadFromStore(String heldRunId) {
        if (!(runtime instanceof PublicationRuntime publication) || !publication.dropsKeptWork()) {
            return false;
        }
        if (stored.confirmed(heldRunId).isEmpty()) {
            return false;
        }
        return (stored.isWhole(heldRunId) && !stored.isPlain(heldRunId)) || !isOnDisk(publication, heldRunId);
    }

    private static boolean isOnDisk(PublicationRuntime publication, String heldRunId) {
        try {
            return publication.checkpointReadable(new RunHandle(heldRunId, heldRunId));
        } catch (RuntimeCallFailedException unanswered) {
            return false; // The disk may be gone, and a pod would wait for it. The store has the build.
        }
    }

    private static UnitNotStartedException notMade(String heldRunId, RuntimeException failure) {
        String why = BuildStoreCalls.nameOf(failure);
        LOG.warnf(WithoutText.of(failure), "run %s: no link to its finished build could be made (%s)", heldRunId, why);
        return UnitNotStartedException.runtime("the build store's link could not be made (" + why + ")");
    }

    private static Duration atMost(Duration most, Duration wanted) {
        Duration shorter = wanted.compareTo(most) < 0 ? wanted : most;
        return shorter.compareTo(LEAST) < 0 ? LEAST : shorter;
    }
}
