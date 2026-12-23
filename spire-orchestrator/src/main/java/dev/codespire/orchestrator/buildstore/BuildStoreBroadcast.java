package dev.codespire.orchestrator.buildstore;

import dev.codespire.contract.store.BuildStoreNotice;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.orchestrator.pipeline.KafkaSends;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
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
            BuildStoresCurrent current = stores.current();
            if (!current.stores().isEmpty() || !current.deleted().isEmpty()) {
                KafkaSends.sendAndAwait(notices, KEY, current, "the list of build stores");
            }
        } catch (RuntimeException unsent) {
            LOG.warnf("The list of build stores was not sent (%s); it is sent again within ten minutes",
                    unsent.getClass().getSimpleName());
        }
    }
}
