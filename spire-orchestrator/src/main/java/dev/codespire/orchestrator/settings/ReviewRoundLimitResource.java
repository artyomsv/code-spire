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
 * The round limit (spire-ui Settings → General), on its own endpoint as the other review settings are: one nullable
 * number, where {@code null} means the default eight.
 */
@Path("/api/settings/review-round-limit")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ReviewRoundLimitResource {

    /** The refusal the settings screen shows as it is. */
    static final String REFUSED = "Enter 0, or a round from 2 to 20.";

    @Inject
    ReviewRoundLimit roundLimit;

    /** The stored limit, or null when unset or invalid; {@code invalidStoredValue} flags a row that is not a limit. */
    public record ReviewRoundLimitView(Integer roundLimit, boolean invalidStoredValue) {
    }

    /** Body of the PUT: a whole number, or null to clear it. A decimal, so that 2.5 is refused, never truncated. */
    public record ReviewRoundLimitInput(BigDecimal roundLimit) {
    }

    @GET
    public ReviewRoundLimitView get() {
        ReviewRoundLimit.Shown shown = roundLimit.shown();
        return new ReviewRoundLimitView(shown.roundLimit(), shown.invalidStoredValue());
    }

    @PUT
    @RolesAllowed("spire-admin")
    public ReviewRoundLimitView set(ReviewRoundLimitInput body) {
        BigDecimal requested = body == null ? null : body.roundLimit();
        if (requested == null) {
            roundLimit.set(null);
            return get();
        }
        if (!ReviewRoundLimit.isAccepted(requested)) {
            throw new BadRequestException(Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN)
                    .entity(REFUSED).build());
        }
        roundLimit.set(requested.intValueExact());
        return get();
    }
}
