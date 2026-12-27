package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.readmodel.PullRequestFindings;
import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * The newest review of the pull request a work item delivered, with its findings, for the Review step
 * (artyomsv/code-spire#624). Read from the review each time and never copied into the item's history, because a finding
 * may quote source. The item and its review are one database snapshot; no forge is asked.
 */
@Path("/api/work-items/{id}/review")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class WorkItemReviewResource {

    @Inject
    ReadSnapshot snapshots;

    @Inject
    WorkItemStore store;

    @Inject
    PullRequestFindings findings;

    /** @param review null before the item has a pull request, and before the reviewer has seen it */
    public record View(PullRequestFindings.Summary review) {
    }

    @GET
    public View get(@PathParam("id") String id) {
        return snapshots.read(c -> read(c, id));
    }

    private View read(Connection c, String id) throws SQLException {
        List<EventEnvelope> events;
        try {
            events = store.history(c, id);
        } catch (IllegalArgumentException invalid) {
            throw new NotFoundException();
        }
        if (events.isEmpty()) {
            throw new NotFoundException();
        }
        PullRequestRef pullRequest = DeliveredPullRequest.of(events);
        WorkItemEvent item = (WorkItemEvent) events.getLast().payload();
        return new View(pullRequest == null ? null
                : findings.of(c, item.repositoryId(), pullRequest).orElse(null));
    }
}
