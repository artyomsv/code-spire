package dev.codespire.contract.store;

import java.util.List;
import java.util.UUID;

/**
 * Every build store that is known, sent after each save and every ten minutes. Stores that were used earlier are in it
 * too, because a finished build stays where it was put.
 *
 * <p>A worker removes a store only when its id is in {@code deleted}. A store that is in neither list stays: an older
 * message, or one of an orchestrator that did not see the store yet, must not take away the keys of a finished build.
 */
public record BuildStoresCurrent(List<SealedBuildStore> stores, List<UUID> deleted) implements BuildStoreNotice {

    public BuildStoresCurrent {
        stores = stores == null ? List.of() : List.copyOf(stores);
        deleted = deleted == null ? List.of() : List.copyOf(deleted);
    }
}
