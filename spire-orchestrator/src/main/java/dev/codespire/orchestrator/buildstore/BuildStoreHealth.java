package dev.codespire.orchestrator.buildstore;

import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.objectstore.ObjectStore;
import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreConnection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.logging.Logger;

/**
 * Whether a build store answers, asked before a delivery. One answer counts for a minute, so many waiting builds ask a
 * store that is down only once.
 */
@ApplicationScoped
public class BuildStoreHealth {

    private static final Logger LOG = Logger.getLogger(BuildStoreHealth.class);

    private static final Duration COUNTS_FOR = Duration.ofMinutes(1);

    @Inject
    SealedBuildStores stores;

    private final Map<UUID, Answer> answers = new ConcurrentHashMap<>();

    private record Answer(boolean isAnswering, long atNanos) {
    }

    /**
     * Asks for the object of this run. "There is no such object" is an answer too: the run worker finds that out and says
     * it, and nothing here decides that a build is lost.
     */
    public boolean isAnswering(UUID storeId, String runId) {
        Answer last = answers.get(storeId);
        if (last != null && nanoTime() - last.atNanos() < COUNTS_FOR.toNanos()) {
            return last.isAnswering();
        }
        boolean isAnswering = ask(storeId, HeldObjectName.of(runId));
        answers.put(storeId, new Answer(isAnswering, nanoTime()));
        return isAnswering;
    }

    /** A run worker had no answer, so for a minute this service asks for none and sends nothing that needs one. */
    public void notAnswering(UUID storeId) {
        answers.put(storeId, new Answer(false, nanoTime()));
    }

    /** Overridden by a test, which has no store. */
    boolean ask(UUID storeId, String name) {
        try {
            Optional<StoreConnection> connection = stores.connection(storeId);
            if (connection.isEmpty()) {
                LOG.warnf("Build store %s: its saved keys cannot be read", storeId);
                return false;
            }
            try (ObjectStore store = ObjectStore.open(connection.orElseThrow())) {
                store.size(name);
                return true;
            }
        } catch (RuntimeException unanswered) {
            LOG.warnf("Build store %s gives no answer: %s", storeId, unanswered instanceof ObjectStoreException named
                    ? named.fault().wireName() : unanswered.getClass().getSimpleName());
            return false;
        }
    }

    long nanoTime() {
        return System.nanoTime();
    }
}
