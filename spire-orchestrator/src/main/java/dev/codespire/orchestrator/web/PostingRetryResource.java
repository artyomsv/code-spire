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

    public static class Address {
        @PathParam("workspace") public String workspace;
        @PathParam("slug") public String slug;
        @PathParam("pr") public long pr;
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response retry(@jakarta.ws.rs.BeanParam Address address, PostingRetry.Binding expected) {
        try {
            retry.retry(new RepoRef(address.workspace, address.slug), address.pr, expected);
            return Response.accepted().build();
        } catch (PostingRetry.Refused refused) {
            return Response.status(Response.Status.CONFLICT).type(MediaType.TEXT_PLAIN)
                    .entity(refused.operatorMessage()).build();
        }
    }
}
