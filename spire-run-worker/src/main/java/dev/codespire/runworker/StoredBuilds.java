package dev.codespire.runworker;

import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.objectstore.HostLookup;
import dev.codespire.objectstore.ObjectStore;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/** What {@link WorkRunWorker} and {@link WorkVerifyWorker} need to know about finished builds in a build store. */
@ApplicationScoped
public class StoredBuilds {

    private static final Logger LOG = Logger.getLogger(StoredBuilds.class);

    static final int TRIES = 3;

    /** Between two tries. */
    static final Duration QUESTION_PAUSE = Duration.ofSeconds(2);

    /** For a store that is asked until it answers, at most {@link #TRIES} times. */
    private static final Duration LONGEST_ASK =
            ObjectStore.CALL_LIMIT.multipliedBy(TRIES).plus(QUESTION_PAUSE.multipliedBy(TRIES - 1));

    /**
     * The most that one build may wait for the answers of its stores. The store of the build it starts from is asked until it
     * answers ({@link CheckpointStart#isUnanswered}), and once more each by the checkpoint's last look and by
     * {@link StoredReads#started}, which then looks up its name for the clone ({@link #cloneAddress}). Its own store is
     * asked until it answers, after the upload ({@link KeptWorkUploads#keep}).
     */
    static final Duration QUESTIONS_OF_A_BUILD = LONGEST_ASK.multipliedBy(2).plus(ObjectStore.CALL_LIMIT.multipliedBy(3));

    /** For a link that is only looked at. */
    private static final Duration UNUSED_LINK = Duration.ofSeconds(1);

    @Inject
    BuildStores stores;

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    @Inject
    HeldDisks disks;

    /** How long a second and a third question wait. Not final: a test does not wait. */
    Duration pause = QUESTION_PAUSE;

    /** One pass begins with no further disk after this time: a try may read a whole object. Not final, for a test. */
    Duration passLimit = Duration.ofMinutes(1);

    /** Not final: a test answers for a name. */
    StoreAddressCheck addresses = new StoreAddressCheck(HostLookup.SYSTEM);

    /**
     * Keeps the stores that a command brought: they have the newest keys, and a worker may never have heard of them.
     *
     * @return false when the database failed for one of them
     */
    boolean learn(String runId, SealedBuildStore... sent) {
        boolean isKept = true;
        for (SealedBuildStore store : sent) {
            isKept &= store == null || stores.learn(store, SealedBuildStore.aadForRun(runId));
        }
        return isKept;
    }

    /** The object of a build that its store confirmed. */
    Optional<HeldObject.Place> confirmed(String runId) {
        return objects.confirmed(runId);
    }

    /** @see HeldObjects#isKeptBy */
    boolean isKeptBy(String runId, RuntimeType arm) {
        return objects.isKeptBy(runId, arm);
    }

    /** @see HeldObjects#isOfAnotherArm */
    boolean isOfAnotherArm(String runId, RuntimeType arm) {
        return objects.isOfAnotherArm(runId, arm);
    }

    /** Asks the store that has the build of this run, once. */
    StoreAnswer ask(String runId) {
        return confirmed(runId).map(stored -> calls.ask(stored.storeId(), stored.name())).orElse(StoreAnswer.ON_DISK);
    }

    /** @throws RuntimeException when this worker does not know the store of this build */
    boolean isPlain(String runId) {
        return calls.isPlain(confirmed(runId).orElseThrow().storeId());
    }

    /**
     * Whether the disk of this build may go, which is the last other copy. Its store must have the whole object now. Over
     * plain {@code http} somebody on the way can read the link that wrote the object, and put another one of the same size
     * in its place. So there the disk stays until no new upload can start with that link, and until the object then opened
     * with the build's own key. What is left: a store checks a link when an upload starts, so one that started in time and
     * is still sent after the margin of {@link KeptWorkUploads#linkLifeAfterConfirmation} can replace the object later.
     *
     * <p>Over plain {@code http} a clone also needs an address that the other readers and this worker do not need
     * ({@link #cloneAddress}). Without the disk such a store would leave the build to nobody who continues it.
     *
     * @param gateLife how long the gate of a build may run, which had such a link
     * @throws RuntimeException when this worker does not know the store, or the row cannot be read
     */
    boolean mayReplaceTheDisk(String runId, Duration gateLife) {
        if (confirmed(runId).isEmpty()) {
            return false;
        }
        if (!isPlain(runId)) {
            return isWhole(runId);
        }
        return objects.wasStoredBefore(runId, KeptWorkUploads.linkLifeAfterConfirmation(gateLife))
                && isWhole(runId) && isReachedByAClone(runId) && isOpened(runId);
    }

    /**
     * The address of the store for a clone. On Kubernetes a clone can look up no name. On Docker it could, but it is made from
     * the same description and uses the address that it is given, so an arm makes no difference here or for the disk.
     *
     * @throws RuntimeException when there is none that it could use; it holds no address
     */
    InetAddress cloneAddress(URI link) {
        return addresses.addressFor(link);
    }

    private boolean isReachedByAClone(String runId) {
        try {
            HeldObject.Place stored = confirmed(runId).orElseThrow();
            // The link is given to nobody. Its host is the one that a clone would call.
            cloneAddress(calls.readLink(stored.storeId(), stored.name(), UNUSED_LINK).uri());
            return true;
        } catch (RuntimeException none) {
            LOG.warnf(WithoutText.of(none), "run %s: a build that starts from this one could not reach its build store"
                    + " without TLS (%s); its disk stays", runId, BuildStoreCalls.nameOf(none));
            return false;
        }
    }

    private boolean isOpened(String runId) {
        try {
            if (calls.opens(objects.find(runId).orElseThrow())) {
                return true;
            }
            LOG.warnf("run %s: what its build store has does not open as this build, or was cut while it was read; its disk"
                    + " stays", runId);
        } catch (RuntimeException unanswered) {
            LOG.warnf(WithoutText.of(unanswered), "run %s: its object in the build store could not be read (%s); its disk"
                    + " stays", runId, BuildStoreCalls.nameOf(unanswered));
        }
        return false;
    }

    /**
     * Whether the store says now that it has the whole object: with the size that it confirmed before. A store that gives no
     * answer has not said it, and here a store whose keys the database did not give is such a store. Every other answer than
     * yes is logged.
     */
    boolean isWhole(String runId) {
        try {
            return isAnsweredWhole(runId);
        } catch (BuildStores.Unread failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: the database did not say how to reach its build store", runId);
            return false;
        }
    }

    /**
     * {@link #isWhole} for a command that brought the store, and for a caller that must not take a failed database for an answer.
     *
     * @param store null when the command named none
     * @throws IllegalStateException when the database failed; a silent store is a "no"
     */
    boolean isSaidWhole(String commandRunId, SealedBuildStore store, String runId) {
        if (!learn(commandRunId, store)) {
            throw new IllegalStateException("The build store of a command could not be kept");
        }
        return isAnsweredWhole(runId);
    }

    private boolean isAnsweredWhole(String runId) {
        Optional<HeldObject.Place> stored = confirmed(runId);
        if (stored.isEmpty()) {
            return false;
        }
        OptionalLong expected = objects.storedBytes(runId);
        try {
            OptionalLong there = calls.size(stored.orElseThrow().storeId(), stored.orElseThrow().name());
            if (expected.isPresent() && expected.equals(there)) {
                return true;
            }
            LOG.warnf("run %s: the build store does not have this whole build: %s now, %s when it was confirmed", runId,
                    named(there), named(expected));
        } catch (BuildStores.Unread failure) {
            throw failure;
        } catch (RuntimeException unanswered) {
            LOG.warnf(WithoutText.of(unanswered), "run %s: the build store did not say whether it has this whole build (%s)",
                    runId, BuildStoreCalls.nameOf(unanswered));
        }
        return false;
    }

    private static String named(OptionalLong size) {
        return size.isPresent() ? size.getAsLong() + " bytes" : "no object";
    }

    /** Asks until the store answers, at most three times: a build that would start from this one fails without it. */
    StoreAnswer askAgain(String runId) {
        StoreAnswer answer = ask(runId);
        for (int tried = 1; tried < TRIES && answer == StoreAnswer.NO_ANSWER && isRested(pause); tried++) {
            answer = ask(runId);
        }
        return answer;
    }

    /** @return false when the worker stops: then nobody asks again */
    static boolean isRested(Duration pause) {
        try {
            Thread.sleep(pause);
            return true;
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    List<String> owedDrops() {
        return disks.owed();
    }

    /** How long one pass may begin with a further disk. A method, because the bean is reached through its proxy. */
    Duration passLimit() {
        return passLimit;
    }

    /** @see HeldDisks#drop */
    boolean drop(String runId, BooleanSupplier removal) {
        return disks.drop(runId, removal);
    }
}
