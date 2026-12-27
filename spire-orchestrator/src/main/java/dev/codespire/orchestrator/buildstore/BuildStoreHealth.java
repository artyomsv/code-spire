package dev.codespire.orchestrator.buildstore;

import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.objectstore.ObjectStore;
import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.logging.Logger;

/**
 * Whether a build store answers. Asked before a delivery that waits for it is sent again, before Retry build is taken, and
 * before a build that starts from a stored one is sent. One answer counts for a minute, so many waiting builds ask a store
 * that is down only once.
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
        Answer found = new Answer(ask(storeId, HeldObjectName.of(runId)), nanoTime());
        // What a run worker reported while this service asked is newer than the question.
        return answers.compute(storeId, (id, now) -> now == last ? found : now).isAnswering();
    }

    /** A run worker had no answer, so for a minute this service asks for none and sends nothing that needs one. */
    public void notAnswering(UUID storeId) {
        answers.put(storeId, new Answer(false, nanoTime()));
    }

    /** Overridden by a test, which has no store. */
    boolean ask(UUID storeId, String name) {
        return probe(storeId, name, Probe.STORE);
    }

    /** Resume requires a fresh answer about this particular bundle, even when the store is healthy. */
    public boolean hasCheckpoint(UUID storeId, String runId) {
        return probe(storeId, HeldObjectName.of(runId), Probe.CHECKPOINT);
    }

    private enum Probe { STORE, CHECKPOINT }

    private boolean probe(UUID storeId, String name, Probe probe) {
        try {
            Optional<StoreConnection> connection = stores.connection(storeId);
            if (connection.isEmpty()) {
                LOG.warnf("Build store %s: its saved keys cannot be read", storeId);
                return false;
            }
            try (ObjectStore store = ObjectStore.open(connection.orElseThrow())) {
                java.util.OptionalLong size = store.size(name);
                return probe == Probe.STORE || size.orElse(0) > 0;
            }
        } catch (RuntimeException unanswered) {
            LOG.warnf(WithoutText.of(unanswered), "Build store %s gives no answer: %s", storeId,
                    unanswered instanceof ObjectStoreException named ? named.fault().wireName() : "it could not be asked");
            return false;
        }
    }

    long nanoTime() {
        return System.nanoTime();
    }
}
