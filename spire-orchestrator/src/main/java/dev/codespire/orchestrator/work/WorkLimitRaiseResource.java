package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Raise limits (artyomsv/code-spire#755, docs/CONTRACT.md): what a raise would do now, and the raise. Admin only, the read
 * too, because it asks the forge for the ticket's labels.
 */
@Path("/api/work-items/{id}/limit-raise")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
public class WorkLimitRaiseResource {
    /** For builds and for repairs. */
    static final int MAX_EXTRA_RUNS = 50;
    static final int NOTE_LENGTH = 1000;

    @Inject WorkLimitRaises raises;
    @Inject SecurityIdentity identity;

    /** @param extraRepairs more repairs of the pull request; 0 when a client does not send it */
    public record Input(long expectedRevision, boolean adoptLimits, long extraRuns, String note, WorkLimitRaise.Numbers newLimits,
                        long extraRepairs) {}

    @GET
    public Response preview(@PathParam("id") String id) {
        WorkLimitRaises.Read read = raises.preview(id);
        return read.refused() == null ? Response.ok(read.preview()).build() : answer(read.refused());
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response raise(@PathParam("id") String id, Input input) {
        validate(input);
        String subject = OidcSubjects.of(identity);
        if (subject == null || subject.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        return answer(raises.raise(new WorkLimitRaises.Command(id, input.expectedRevision(), input.adoptLimits(), input.extraRuns(),
                input.extraRepairs(), input.note(), input.newLimits(), subject)));
    }

    private static void validate(Input input) {
        if (input == null || input.expectedRevision() < 1) throw new BadRequestException("The current work-item revision is required");
        if (input.note() == null || input.note().isBlank()) throw new BadRequestException("A note is required");
        if (input.note().length() > NOTE_LENGTH) throw new BadRequestException("The note may have at most " + NOTE_LENGTH + " characters");
        if (input.extraRuns() < 0 || input.extraRuns() > MAX_EXTRA_RUNS)
            throw new BadRequestException("The number of more builds is from 0 to " + MAX_EXTRA_RUNS);
        if (input.extraRepairs() < 0 || input.extraRepairs() > MAX_EXTRA_RUNS)
            throw new BadRequestException("The number of more repairs is from 0 to " + MAX_EXTRA_RUNS);
        if (!input.adoptLimits() && input.extraRuns() == 0 && input.extraRepairs() == 0)
            throw new BadRequestException("Adopt the current limits, or add builds or repairs");
        if (input.newLimits() == null) throw new BadRequestException("The confirmed new limits are required");
    }

    private static Response answer(WorkItemTransitions.Outcome outcome) {
        return Response.status(outcome.status()).entity(outcome.body()).build();
    }
}
