package dev.codespire.runworker;

import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.runtime.RuntimeType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Nothing is in a build store, unless a case says so. The parent would open a database. */
class FakeStoredBuilds extends StoredBuilds {
    static final UUID STORE = UUID.fromString("00000000-0000-0000-0000-000000000674");

    StoreAnswer answer = StoreAnswer.ON_DISK;
    boolean isConfirmed;
    /** Whether another arm holds the builds. */
    boolean isForeign;
    List<String> owedDrops = List.of();
    final List<String> dropped = new ArrayList<>();
    /** Runs while a disk is freed. */
    Runnable whenDropped = () -> { };
    final List<SealedBuildStore> learned = new ArrayList<>();
    int asked;
    /** Runs when the store is asked for a build. */
    Runnable whenAsked = () -> { };
    Duration gateLife;

    @Override boolean learn(String runId, SealedBuildStore... sent) {
        Arrays.stream(sent).filter(store -> store != null).forEach(learned::add);
        return true;
    }

    @Override boolean isSaidWhole(String commandRunId, SealedBuildStore store, String runId) {
        learn(commandRunId, store);
        return isWhole(runId);
    }

    @Override Optional<HeldObject.Place> confirmed(String runId) {
        return isConfirmed ? Optional.of(new HeldObject.Place(STORE, "TEST-object")) : Optional.empty();
    }

    @Override boolean isKeptBy(String runId, RuntimeType arm) {
        return isConfirmed;
    }

    @Override boolean isOfAnotherArm(String runId, RuntimeType arm) {
        return isForeign;
    }

    @Override StoreAnswer ask(String runId) {
        asked++;
        whenAsked.run();
        return answer;
    }

    @Override boolean isWhole(String runId) {
        return ask(runId) == StoreAnswer.THERE;
    }

    @Override boolean isPlain(String runId) {
        return false;
    }

    /** StoredBuildsTest proves the rule. */
    @Override boolean mayReplaceTheDisk(String runId, Duration given) {
        gateLife = given;
        return isWhole(runId);
    }

    @Override List<String> owedDrops() {
        return owedDrops;
    }

    /** Nobody uses the build here; HeldBuildStoreTest proves who is in the way. */
    @Override boolean drop(String runId, BooleanSupplier removal) {
        whenDropped.run();
        return removal.getAsBoolean() && dropped.add(runId);
    }
}
