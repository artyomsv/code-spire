package dev.codespire.orchestrator.web;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.PostingRetry;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/api/reviews/{workspace}/{slug}/{pr}/retry-posting")
@RolesAllowed("spire-admin")
public class PostingRetryResource {
    @Inject PostingRetry retry;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response retry(@PathParam("workspace") String workspace, @PathParam("slug") String slug,
                          @PathParam("pr") long pr, PostingRetry.Binding expected) {
        try {
            retry.retry(new RepoRef(workspace, slug), pr, expected);
            return Response.accepted().build();
        } catch (PostingRetry.Refused refused) {
            return Response.status(Response.Status.CONFLICT).type(MediaType.TEXT_PLAIN)
                    .entity(refused.getMessage()).build();
        }
    }
}
