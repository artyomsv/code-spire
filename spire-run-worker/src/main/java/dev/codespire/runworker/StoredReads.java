package dev.codespire.runworker;

import dev.codespire.objectstore.SignedLink;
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
import java.util.function.BiPredicate;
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

    static final String OF_ANOTHER_ARM = "Another runtime holds the build that this one starts from; nothing was started";

    /** Less than an init container may take (300 s), so a silent store is named as the reason. */
    private static final Duration CLONE_BUDGET = Duration.ofSeconds(240);
    private static final Duration CHECK_BUDGET = Duration.ofSeconds(600);
    private static final Duration PUBLISHER_BUDGET = Duration.ofSeconds(120);
    /** The same on an arm whose publisher may work for ten minutes: what is left is for the clone and the push. */
    private static final Duration LONG_PUBLISHER_BUDGET = Duration.ofSeconds(480);
    /** What such a publisher keeps of its permit for the clone and the push. */
    private static final Duration AFTER_THE_READ = Duration.ofSeconds(60);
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

    @Inject
    PublicationPlaces places;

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
        if (!isReadFromStore(heldRunId, PublicationRuntime::isWholeOnDisk)) {
            return Optional.empty();
        }
        return Optional.of(link(heldRunId, new Use(limit.plus(CHECK_START), atMost(CHECK_BUDGET, limit.dividedBy(2)))));
    }

    /** What the publisher of a permit gets; empty when it reads the disk. */
    Optional<Map<String, String>> forPublisher(String heldRunId, Instant permitEnd) {
        if (!isPublishedFromStore(heldRunId)) {
            return Optional.empty();
        }
        Duration left = Duration.between(Instant.now(), permitEnd);
        Duration open = left.isNegative() ? Duration.ZERO : left;
        return Optional.of(link(heldRunId, new Use(open.plus(publishWindow()).plus(LEAST), publisherBudget(open))));
    }

    /** @param open what is left of the permit */
    private Duration publisherBudget(Duration open) {
        return isUnitKept() ? atMost(PUBLISHER_BUDGET, open.dividedBy(2))
                : atMost(LONG_PUBLISHER_BUDGET, open.minus(AFTER_THE_READ));
    }

    private boolean isUnitKept() {
        return !(runtime instanceof PublicationRuntime publication) || publication.unitOutlivesItsWork();
    }

    private Duration publishWindow() {
        return runtime instanceof PublicationRuntime publication ? publication.storedPublishWindow() : runtime.publishWindow();
    }

    /**
     * On an arm that keeps no mark of a publication the place is chosen once for a permit and kept in the build's row. A
     * later look could give the other place, and a publisher that read the first one may have pushed already.
     */
    private boolean isPublishedFromStore(String heldRunId) {
        boolean isKeptInItsRow = !isUnitKept() && stored.confirmed(heldRunId).isPresent();
        if (!isKeptInItsRow) {
            return isReadFromStore(heldRunId, PublicationRuntime::isWholeOnDisk);
        }
        return places.once(heldRunId, () -> isReadFromStore(heldRunId, PublicationRuntime::isWholeOnDisk)
                ? PublicationPlaces.Place.STORE : PublicationPlaces.Place.DISK) == PublicationPlaces.Place.STORE;
    }

    /**
     * The unit to create for a saved one: itself, unless its clone starts from another build that is read from a store. Then
     * the clone mounts no disk of that build, and gets a link and an address ({@link StoredBuilds#cloneAddress}).
     *
     * @throws UnitNotStartedException when no link could be made, or when another arm holds that build
     */
    RunUnitSpec started(RunUnitSpec unit) {
        Optional<String> previous = unit.init().mounts().stream().map(Mount::run).filter(run -> run != null).findFirst();
        if (previous.isEmpty() || !isReadFromStore(previous.orElseThrow(), PublicationRuntime::checkpointReadable)) {
            return unit;
        }
        if (stored.isOfAnotherArm(previous.orElseThrow(), runtime.type())) {
            throw UnitNotStartedException.runtime(OF_ANOTHER_ARM);
        }
        Map<String, String> store = link(previous.orElseThrow(), new Use(runtime.fetchWindow().plus(LEAST), CLONE_BUDGET));
        try {
            return withStore(unit, store);
        } catch (RuntimeException failure) {
            throw notMade(previous.orElseThrow(), failure);
        }
    }

    private RunUnitSpec withStore(RunUnitSpec unit, Map<String, String> store) {
        ContainerSpec init = unit.init();
        Map<String, String> environment = new HashMap<>(init.environment());
        environment.putAll(store);
        environment.put("SPIRE_CHECKPOINT_DIR", CHECKPOINT_PATH);
        environment.put(StoreLink.ADDRESS, stored.cloneAddress(URI.create(store.get(StoreLink.VARIABLE))).getHostAddress());
        List<Mount> own = init.mounts().stream().filter(mount -> mount.run() == null).toList();
        ContainerSpec clone = new ContainerSpec(init.image(), init.argv(), environment, own, init.entrypoint());
        Set<String> hosts = new HashSet<>(unit.fetchHosts());
        if (!hosts.isEmpty()) { // None means that the forge has no usable host, and the arm must still see that.
            hosts.add(StoreLink.of(clone).orElseThrow().target());
        }
        return unit.withInit(clone).withFetchHosts(hosts);
    }

    /**
     * What a reader of the store gets beside its own environment.
     *
     * @throws UnitNotStartedException when no link could be made; it names no address
     */
    private Map<String, String> link(String heldRunId, Use use) {
        try {
            HeldObject object = objects.find(heldRunId).orElseThrow();
            SignedLink link = calls.readLink(object.storeId(), object.name(), use.life());
            Map<String, String> environment = Map.of(StoreLink.VARIABLE, link.uri().toString(),
                    StoreSecrets.KEY, object.dataKey(), StoreSecrets.RUN, object.runId(),
                    BUDGET, Long.toString(use.budget().toSeconds()));
            StoreSecrets.register(heldRunId, environment);
            return environment;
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
     *
     * @param onDisk what this reader needs of the disk: a clone needs less of a unit than a check or a publisher
     */
    private boolean isReadFromStore(String heldRunId, BiPredicate<PublicationRuntime, RunHandle> onDisk) {
        if (!(runtime instanceof PublicationRuntime publication) || !publication.dropsKeptWork()) {
            return false;
        }
        if (stored.confirmed(heldRunId).isEmpty()) {
            return false;
        }
        if (stored.isWhole(heldRunId) && !stored.isPlain(heldRunId)) {
            return true;
        }
        try {
            return !onDisk.test(publication, new RunHandle(heldRunId, heldRunId));
        } catch (RuntimeCallFailedException unanswered) {
            return true; // The disk may be gone, and a pod would wait for it. The store has the build.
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
