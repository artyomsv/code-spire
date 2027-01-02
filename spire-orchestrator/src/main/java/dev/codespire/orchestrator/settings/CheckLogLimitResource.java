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

/** The CI log limit (spire-ui Settings → General): one nullable number, where {@code null} means the default, 16384 KiB. */
@Path("/api/settings/check-log-limit")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CheckLogLimitResource {

    /** The refusal the settings screen shows as it is. */
    static final String REFUSED = "CI log limit must be a whole number of KiB from "
            + CheckLogLimit.MIN_KIB + " to " + CheckLogLimit.MAX_KIB + ", or empty for " + CheckLogLimit.DEFAULT_KIB + ".";

    @Inject
    CheckLogLimit limit;

    /** The stored limit, or null when unset or invalid; {@code invalidStoredValue} flags a row that is not a limit. */
    public record CheckLogLimitView(Integer limitKib, boolean invalidStoredValue) {
    }

    /** Body of the PUT: a whole number, or null to clear it. A decimal, so that 300.5 is refused, never truncated. */
    public record CheckLogLimitInput(BigDecimal limitKib) {
    }

    @GET
    public CheckLogLimitView get() {
        CheckLogLimit.Shown shown = limit.shown();
        return new CheckLogLimitView(shown.limitKib(), shown.invalidStoredValue());
    }

    @PUT
    @RolesAllowed("spire-admin")
    public CheckLogLimitView set(CheckLogLimitInput body) {
        BigDecimal requested = body == null ? null : body.limitKib();
        if (requested == null) {
            limit.set(null);
            return get();
        }
        if (!CheckLogLimit.isAccepted(requested)) {
            throw new BadRequestException(Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN)
                    .entity(REFUSED).build());
        }
        limit.set(requested.intValueExact());
        return get();
    }
}
