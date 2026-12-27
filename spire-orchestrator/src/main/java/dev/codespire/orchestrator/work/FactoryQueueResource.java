package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.readmodel.ReadSnapshot;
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
    ReadSnapshot snapshots;

    @Inject
    FactoryQueueView queue;

    /**
     * @param slots   null when no run worker ever reported; {@code waiting} is then the work that the next pass sends
     * @param workers the ones {@code slots} is the sum of; empty when none takes factory work now
     */
    public record View(Long slots, int inUse, int waiting, List<RunWorkers.Seen> workers) {
    }

    private record Raw(FactoryQueueView.Found queue, List<RunWorkers.Seen> workers) {
    }

    @GET
    public View get() {
        Raw raw = snapshots.read(c -> {
            FactoryQueueView.Found found = queue.findIn(c);
            return new Raw(found, RunWorkers.seen(c, found.usage().workers()));
        });
        FactoryQueueView.Shown shown = raw.queue().shown();
        return new View(shown.slots(), shown.inUse(), shown.waiting(), raw.workers());
    }
}
