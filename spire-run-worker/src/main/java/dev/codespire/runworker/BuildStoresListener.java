package dev.codespire.runworker;

import dev.codespire.contract.store.BuildStoreNotice;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.secrets.WithoutText;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;

/**
 * Reads the list of build stores that the orchestrator sends after each change and every ten minutes. A worker that was
 * down when the keys changed has the new ones after the next list.
 */
@ApplicationScoped
public class BuildStoresListener {

    private static final Logger LOG = Logger.getLogger(BuildStoresListener.class);

    @Inject
    BuildStores stores;

    @Incoming("build-stores-in")
    @Blocking
    public void onNotice(BuildStoreNotice notice) {
        try {
            switch (notice) {
                case null -> { } // The deserializer has logged it.
                case BuildStoresCurrent current -> stores.apply(current);
            }
        } catch (RuntimeException failure) {
            LOG.warn("the list of build stores was not applied; the next one repeats it", WithoutText.of(failure));
        }
    }
}
