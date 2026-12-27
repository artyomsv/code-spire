package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Response;

/**
 * Dismisses the bell's row about a run past the slot limit. Not the run's own {@code attention-ack}: a run can end with
 * a refused push while the dismissal is on its way, and nobody saw that one yet.
 */
@Path("/api/runs")
public class RunSlotLimitResource {

    @Inject
    FactoryRunProjection runs;

    @Inject
    FactoryQueueAttentionRows rows;

    @Inject
    AttentionBroadcaster broadcaster;

    /** Both roles, as for the other rows about a run: it changes what the bell shows and nothing else. */
    @POST
    @Path("/{runId:.+}/slot-limit-ack")
    @RolesAllowed({"spire-viewer", "spire-admin"})
    public Response dismiss(@PathParam("runId") String runId) {
        if (!runs.exists(runId)) {
            throw new NotFoundException("no such run: " + runId);
        }
        rows.dismiss(runId);
        broadcaster.refresh();
        return Response.noContent().build();
    }
}
