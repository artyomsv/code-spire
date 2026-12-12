package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.review.checks.ChecksRecheckStore;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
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
 * "Automatic restart" (spire-ui Settings → General). The five values are saved together, and a shorter interval also
 * brings the reads and the restarts already scheduled forward, so a change is not held up by the old interval.
 */
@Path("/api/settings/automatic-restart")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AutomaticRestartResource {

    static final String INCOMPLETE = "Send both switches, the interval, the window and the maximum.";

    private static final int NOT_A_WHOLE_NUMBER = -1;

    @Inject
    AutomaticRestartSettings settings;

    @Inject
    ChecksRecheckStore rechecks;

    @Inject
    ReviewRestartStore restarts;

    /** The values in force; with {@code invalidStoredValue} the defaults, while nothing is restarted. */
    public record AutomaticRestartView(boolean skipped, boolean failed, int intervalMinutes, int windowHours,
                                       int maximum, boolean invalidStoredValue) {
    }

    /** Body of the PUT. Decimals, so that 7.5 is refused and never cut to 7. */
    public record AutomaticRestartInput(Boolean skipped, Boolean failed, BigDecimal intervalMinutes,
                                        BigDecimal windowHours, BigDecimal maximum) {

        boolean complete() {
            return skipped != null && failed != null && intervalMinutes != null && windowHours != null && maximum != null;
        }
    }

    @GET
    public AutomaticRestartView get() {
        AutomaticRestart values = settings.orDefault();
        return new AutomaticRestartView(values.skipped(), values.failed(), values.intervalMinutes(),
                values.windowHours(), values.maximum(), settings.damaged());
    }

    @PUT
    @RolesAllowed("spire-admin")
    public AutomaticRestartView set(AutomaticRestartInput body) {
        if (body == null || !body.complete()) throw refused(INCOMPLETE);
        AutomaticRestart values = new AutomaticRestart(body.skipped(), body.failed(), whole(body.intervalMinutes()),
                whole(body.windowHours()), whole(body.maximum()));
        values.refusal().ifPresent(reason -> {
            throw refused(reason);
        });
        settings.set(values);
        rechecks.bringForward(values.interval());
        restarts.bringForward(values.interval());
        return get();
    }

    /** The number when it is a whole one an int holds; else one that every range refuses. */
    private static int whole(BigDecimal value) {
        try {
            return value.intValueExact();
        } catch (ArithmeticException notWhole) {
            return NOT_A_WHOLE_NUMBER;
        }
    }

    private static BadRequestException refused(String reason) {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN)
                .entity(reason).build());
    }
}
