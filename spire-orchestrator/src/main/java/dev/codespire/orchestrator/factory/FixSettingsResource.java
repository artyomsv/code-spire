package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Whether {@code /fix} may start a run on a repository, on the repository's Factory tab ({@link FixSettings}). */
@Path("/api/repositories/{repository}/factory/fix")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class FixSettingsResource {

    @Inject
    FixSettings settings;

    @Inject
    FixReadiness readiness;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    SecurityIdentity identity;

    /**
     * @param problem why a {@code /fix} would be refused now, or null. Given with the switch off too, so the form can say it
     *     at the moment the switch is turned on
     */
    public record View(long revision, boolean enabled, String problem, String updatedBy, Instant updatedAt) {
    }

    @GET
    public View get(@PathParam("repository") UUID repository) {
        repositories.get(repository).orElseThrow(NotFoundException::new);
        return view(repository, settings.get(repository));
    }

    /** A problem does not refuse the save: the switch may be turned on first and the build setup made after it. */
    @PUT
    public View save(@PathParam("repository") UUID repository, FixSettings.Input input) {
        String actor = OidcSubjects.of(identity);
        if (actor.isBlank()) {
            throw new ForbiddenException("A verified operator identity is required");
        }
        try {
            return view(repository, settings.save(repository, input, actor));
        } catch (FixSettings.Refused refused) {
            int status = switch (refused.reason()) {
                case "repository_unknown" -> 404;
                case "fix_settings_changed" -> 409;
                default -> 400;
            };
            throw new WebApplicationException(Response.status(status).type(MediaType.APPLICATION_JSON)
                    .entity(Map.of("reason", refused.reason())).build());
        }
    }

    private View view(UUID repository, FixSettings.Settings saved) {
        return new View(saved.revision(), saved.enabled(), readiness.problem(repository).orElse(null),
                saved.updatedBy(), saved.updatedAt());
    }
}
