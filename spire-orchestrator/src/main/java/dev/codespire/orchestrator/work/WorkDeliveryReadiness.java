package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;

/** Whether a delivery can get its permit now. One that must wait has its reason on its row, and a later pass asks again. */
@ApplicationScoped
class WorkDeliveryReadiness {

    @Inject
    WorkDeliveryHosts hosts;

    @Inject
    WorkDeliveryStores stores;

    /** The host first: with nobody at work who can read the build, what its store says does not help. */
    boolean mustWait(UUID attempt, String runId) {
        return hosts.mustWait(attempt, runId) || stores.mustWait(attempt, runId);
    }
}
