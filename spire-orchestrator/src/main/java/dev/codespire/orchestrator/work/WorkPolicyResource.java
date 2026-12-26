package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicy;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.util.*;

@Path("/api/work-policy") @RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
public class WorkPolicyResource {
    @Inject WorkPolicyRegistry registry;
    @Inject WorkProfileVersions versions;
    @GET @Path("/profiles") public List<WorkPolicy.Profile> profiles() { return registry.profiles(); }
    @POST @Path("/profiles") public Response create(WorkPolicy.Profile profile) {
        try { return Response.status(201).entity(registry.createVersion(profile)).build(); }
        catch (IllegalArgumentException invalid) { throw refused(invalid); }
    }
    @POST @Path("/profiles/versions") public Response createVersion(WorkProfileVersions.Creation creation) {
        try { return Response.status(201).entity(versions.create(creation)).build(); }
        catch (IllegalArgumentException invalid) { throw refused(invalid); }
    }
    @POST @Path("/profiles/{id}/moves") public WorkProfileVersions.Result move(@PathParam("id") UUID id, WorkProfileVersions.Move move) {
        try { return versions.move(id, move); }
        catch (IllegalArgumentException invalid) { throw refused(invalid); }
    }
    @GET @Path("/repositories/{id}") public WorkPolicyRegistry.Policy get(@PathParam("id") UUID id) { return registry.get(id); }
    @PUT @Path("/repositories/{id}") public WorkPolicyRegistry.Policy save(@PathParam("id") UUID id, WorkPolicyRegistry.Input input) {
        try { return registry.save(id, input); }
        catch (IllegalArgumentException invalid) { throw refused(invalid); }
    }

    /** The reason goes in the body: an exception made from a message alone answers with an empty one. */
    private static BadRequestException refused(IllegalArgumentException invalid) {
        return new BadRequestException(Response.status(400).type(MediaType.TEXT_PLAIN).entity(invalid.getMessage()).build());
    }
}
