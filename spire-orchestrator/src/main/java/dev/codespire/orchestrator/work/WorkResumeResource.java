package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/api/work-items/{id}/resume-preview")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
public class WorkResumeResource {
    @Inject WorkResumePreview previews;
    @Inject SecurityIdentity identity;

    @GET
    public Response preview(@PathParam("id") String id) {
        if (OidcSubjects.of(identity).isBlank()) throw new ForbiddenException("A verified operator identity is required");
        return Response.ok(previews.preview(id)).header("Cache-Control", "no-store").build();
    }
}
