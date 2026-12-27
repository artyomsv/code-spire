package dev.codespire.runworker;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The work that threads of this process have in hand, by its id, so recovery passes it by.
 *
 * <p>Counted, because the slots are not ordered: two deliveries of one record can be in hand at once, and the one that
 * was refused must not take away the mark of the one that works.
 */
final class ActiveWork<K> {

    private final Map<K, Integer> inHand = new ConcurrentHashMap<>();

    void enter(K id) {
        inHand.merge(id, 1, Integer::sum);
    }

    /** @return false when another thread has it in hand: then nothing was entered, and nothing is to be left */
    boolean enterAlone(K id) {
        return inHand.putIfAbsent(id, 1) == null;
    }

    /** Gives back one {@link #enter}, or a successful {@link #enterAlone}. */
    void leave(K id) {
        inHand.computeIfPresent(id, (same, count) -> count > 1 ? count - 1 : null);
    }

    /** What is in hand at this moment. */
    Set<K> ids() {
        return Set.copyOf(inHand.keySet());
    }

    boolean contains(K id) {
        return inHand.containsKey(id);
    }

    boolean isEmpty() {
        return inHand.isEmpty();
    }

    List<K> names() {
        return List.copyOf(inHand.keySet());
    }
}
