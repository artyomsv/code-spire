package dev.codespire.orchestrator.buildstore;

import dev.codespire.contract.store.BuildStoreNotice;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.orchestrator.pipeline.KafkaSends;
import io.quarkus.scheduler.Scheduled;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

/**
 * Tells every run worker all build stores ({@code cs.build-stores}): after each change, and again every ten minutes. A run
 * worker needs the newest keys of a store that has old builds, and one that was down when they changed has them after the
 * next repeat.
 */
@ApplicationScoped
public class BuildStoreBroadcast {

    private static final Logger LOG = Logger.getLogger(BuildStoreBroadcast.class);

    /** One key, so the lists stay in order. */
    private static final String KEY = "build-stores";

    /** A store with its keys is a few kilobytes, and a broker takes a megabyte. */
    private static final int STORES_IN_ONE = 20;

    private static final int DELETED_IN_ONE = 1000;

    @Inject
    SealedBuildStores stores;

    @Inject
    @Channel("build-stores-out")
    Emitter<BuildStoreNotice> notices;

    /** Never throws: the change is saved, and the next repeat says the same. */
    @Scheduled(every = "${spire.build-stores-interval}", delayed = "30s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP, skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void send() {
        try {
            for (BuildStoresCurrent part : parts(stores.current())) {
                KafkaSends.sendAndAwait(notices, KEY, part, "a part of the list of build stores");
            }
        } catch (RuntimeException unsent) {
            LOG.warn("The list of build stores was not sent; it is sent again within ten minutes", WithoutText.of(unsent));
        }
    }

    /**
     * The list in records that a broker takes. The ids of deleted stores are never forgotten, so one record would grow
     * until every send of it fails. A run worker applies each part alone: it keeps a store that a part does not name.
     */
    static List<BuildStoresCurrent> parts(BuildStoresCurrent all) {
        List<BuildStoresCurrent> parts = new ArrayList<>();
        for (int from = 0; from < all.stores().size(); from += STORES_IN_ONE) {
            parts.add(new BuildStoresCurrent(
                    all.stores().subList(from, Math.min(from + STORES_IN_ONE, all.stores().size())), List.of()));
        }
        for (int from = 0; from < all.deleted().size(); from += DELETED_IN_ONE) {
            parts.add(new BuildStoresCurrent(List.of(),
                    all.deleted().subList(from, Math.min(from + DELETED_IN_ONE, all.deleted().size()))));
        }
        return parts;
    }
}
