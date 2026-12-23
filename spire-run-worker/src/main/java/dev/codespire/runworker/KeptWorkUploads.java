package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.SecretScrub;
import dev.codespire.secrets.SignedLinkSecrets;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * Asks the arm to put a finished build in its build store, and says where the build is kept. It never fails a build: one
 * that did not go to the store stays on the disk, and the ready says why.
 */
@ApplicationScoped
public class KeptWorkUploads {

    private static final Logger LOG = Logger.getLogger(KeptWorkUploads.class);

    /** Longer than an upload may take, and no longer: whoever has the link can write the object. */
    private static final Duration LINK_LIFE = Duration.ofMinutes(30);

    /** The arm says that a build was sent, and nobody asked the store for it yet. */
    static final String NOT_CONFIRMED = "not_confirmed";

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    /** A finished build that has work to keep. */
    record Kept(RunHandle handle, RunResult.RunWorkReady ready) {
    }

    /**
     * @param seen what the unit's own containers already said about an upload
     */
    HeldIn keep(PublicationRuntime runtime, Kept kept, StoreReport seen) {
        String runId = kept.ready().runId();
        try {
            Optional<HeldObject> object = objects.find(runId);
            if (object.isEmpty()) {
                return HeldIn.disk(HeldIn.UNREADABLE);
            }
            if (seen.bytes().isEmpty() && seen.failure().isEmpty() && !isTried(runtime, kept, object.orElseThrow(), seen)) {
                return HeldIn.disk(HeldIn.NOT_SUPPORTED);
            }
        } catch (RuntimeException failure) {
            LOG.warnf("run %s: its finished build was not sent to the build store (%s); it stays on the disk", runId,
                    BuildStoreCalls.nameOf(failure));
            return HeldIn.disk(HeldIn.NO_REPORT);
        }
        String unconfirmed = seen.bytes().isPresent() ? NOT_CONFIRMED : HeldIn.NO_REPORT;
        return HeldIn.disk(seen.failure().orElse(unconfirmed));
    }

    /** @return false when the arm has no way to send a build */
    private boolean isTried(PublicationRuntime runtime, Kept kept, HeldObject object, StoreReport seen) {
        Map<String, String> environment = environmentOf(object, kept.ready().head());
        String secrets = object.runId() + LiveSecrets.STORE;
        LiveSecrets.register(secrets, () -> SecretScrub.of(secretsIn(environment)));
        boolean isTried = runtime.storeKeptWork(kept.handle(), environment, seen::accept);
        if (!isTried) {
            LiveSecrets.forget(secrets); // No container was told them.
        }
        return isTried;
    }

    /** What {@code spire-handoff-store} reads. The arm adds where the bundles are and how long it may take. */
    private Map<String, String> environmentOf(HeldObject object, String head) {
        SignedLink link = calls.writeLink(object.storeId(), object.name(), LINK_LIFE);
        return Map.of("SPIRE_STORE_PUT_URL", link.uri().toString(),
                "SPIRE_STORE_KEY", object.dataKey(),
                "SPIRE_STORE_RUN", object.runId(),
                "SPIRE_STORE_HEAD", head,
                "SPIRE_BUNDLE_MAX_BYTES", Long.toString(RunUnitBuilder.BUNDLE_MAX_BYTES));
    }

    private static List<SecretScrub.Credential> secretsIn(Map<String, String> environment) {
        List<SecretScrub.Credential> secrets =
                new ArrayList<>(SignedLinkSecrets.of(environment.get("SPIRE_STORE_PUT_URL")));
        secrets.add(new SecretScrub.Credential(null, environment.get("SPIRE_STORE_KEY")));
        return secrets;
    }
}
