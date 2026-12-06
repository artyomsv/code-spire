package dev.codespire.orchestrator.settings;

import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.math.BigDecimal;

/**
 * Max repository agents per review (spire-ui Settings → General), on its own endpoint as the Review diff limit is: one
 * nullable number, where {@code null} means the default four.
 */
@Path("/api/settings/review-max-agents")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ReviewMaxAgentsResource {

    /** The refusal the settings screen shows as it is. */
    static final String REFUSED = "Max repository agents must be a whole number from 0 to 16, or empty for 4.";

    @Inject
    ReviewMaxAgents maxAgents;

    /** The stored cap, or null when unset or invalid; {@code invalidStoredValue} flags a row that is not a valid cap. */
    public record ReviewMaxAgentsView(Integer maxAgents, boolean invalidStoredValue) {
    }

    /** Body of the PUT: a whole number, or null to clear it. A decimal, so that 2.5 is refused, never truncated. */
    public record ReviewMaxAgentsInput(BigDecimal maxAgents) {
    }

    @GET
    public ReviewMaxAgentsView get() {
        ReviewMaxAgents.Shown shown = maxAgents.shown();
        return new ReviewMaxAgentsView(shown.maxAgents(), shown.invalidStoredValue());
    }

    @PUT
    @RolesAllowed("spire-admin")
    public ReviewMaxAgentsView set(ReviewMaxAgentsInput body) {
        BigDecimal requested = body == null ? null : body.maxAgents();
        if (requested == null) {
            maxAgents.set(null);
            return get();
        }
        if (!ReviewMaxAgents.isAccepted(requested)) {
            throw new BadRequestException(Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN)
                    .entity(REFUSED).build());
        }
        maxAgents.set(requested.intValueExact());
        return get();
    }
}
