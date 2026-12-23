package dev.codespire.runworker;

import dev.codespire.contract.store.SealedBuildStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** What {@link WorkRunWorker} and {@link WorkVerifyWorker} need to know about finished builds in a build store. */
@ApplicationScoped
public class StoredBuilds {

    static final int TRIES = 3;

    @Inject
    BuildStores stores;

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    @Inject
    HeldDisks disks;

    /** How long a second and a third question wait. Not final: a test does not wait. */
    Duration pause = Duration.ofSeconds(2);

    /** Keeps the stores that a command brought: they have the newest keys, and a worker may never have heard of them. */
    void learn(String runId, SealedBuildStore... sent) {
        for (SealedBuildStore store : sent) {
            if (store != null) {
                stores.learn(store, SealedBuildStore.aadForRun(runId));
            }
        }
    }

    /** The object of a build that its store confirmed. */
    Optional<HeldObject.Place> confirmed(String runId) {
        return objects.confirmed(runId);
    }

    /** Asks the store that has the build of this run, once. */
    StoreAnswer ask(String runId) {
        return confirmed(runId).map(stored -> calls.ask(stored.storeId(), stored.name())).orElse(StoreAnswer.ON_DISK);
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

    /** @see HeldDisks#drop */
    boolean drop(String runId, BooleanSupplier removal) {
        return disks.drop(runId, removal);
    }
}
