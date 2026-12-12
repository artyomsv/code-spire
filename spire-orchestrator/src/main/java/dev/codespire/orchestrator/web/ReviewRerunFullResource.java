package dev.codespire.orchestrator.web;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.ReviewRerunService;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.Map;

/**
 * Re-run as full review (round-aware re-review slice 4): as {@code POST /api/reviews/…/rerun}, and the round count
 * starts again, so the run reviews the whole pull request as round 1. Open and declined findings are kept. Its own
 * resource, as {@code /api/reviews/register} is, so {@link ReviewsResource} does not grow.
 */
@Path("/api/reviews/{workspace}/{slug}/{pr}/rerun-full")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
public class ReviewRerunFullResource {

    @Inject
    ReviewRerunService rerunService;

    @POST
    public Map<String, Object> rerunFull(@PathParam("workspace") String workspace,
                                         @PathParam("slug") String slug,
                                         @PathParam("pr") long pr) {
        boolean started = rerunService.rerunFull(workspace, slug, pr);
        return Map.of("reviewId", ReviewIds.reviewId(new RepoRef(workspace, slug), pr), "started", started);
    }
}
