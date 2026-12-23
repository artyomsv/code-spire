package dev.codespire.orchestrator.work;

import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

/** The build slots and the length of the line for them. An item's own place is on the item ({@link WorkItemResource}). */
@Path("/api/factory-queue")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class FactoryQueueResource {

    @Inject
    FactoryQueueView queue;

    @Inject
    RunWorkers workers;

    /**
     * @param slots   null when no run worker ever reported; {@code waiting} is then the work that the next pass sends
     * @param workers the ones {@code slots} is the sum of; empty when none was seen lately
     */
    public record View(Long slots, int inUse, int waiting, List<RunWorkers.Seen> workers) {
    }

    @GET
    public View get() {
        FactoryQueueView.Shown shown = queue.read();
        return new View(shown.slots(), shown.inUse(), shown.waiting(), workers.seenLately());
    }
}
