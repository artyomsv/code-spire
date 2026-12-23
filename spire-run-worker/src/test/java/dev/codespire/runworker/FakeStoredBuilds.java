package dev.codespire.runworker;

import dev.codespire.contract.store.SealedBuildStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Nothing is in a build store, unless a case says so. The parent would open a database. */
class FakeStoredBuilds extends StoredBuilds {
    static final UUID STORE = UUID.fromString("00000000-0000-0000-0000-000000000674");

    StoreAnswer answer = StoreAnswer.ON_DISK;
    boolean isConfirmed;
    List<String> owedDrops = List.of();
    final List<String> dropped = new ArrayList<>();
    final List<SealedBuildStore> learned = new ArrayList<>();
    int asked;

    @Override void learn(String runId, SealedBuildStore... sent) {
        Arrays.stream(sent).filter(store -> store != null).forEach(learned::add);
    }

    @Override Optional<HeldObject> confirmed(String runId) {
        return isConfirmed ? Optional.of(new HeldObject(runId, STORE, "TEST-object", "TEST-data-key", true)) : Optional.empty();
    }

    @Override StoreAnswer ask(String runId) {
        asked++;
        return answer;
    }

    @Override List<String> owedDrops() {
        return owedDrops;
    }

    @Override void dropped(String runId) {
        dropped.add(runId);
    }
}
