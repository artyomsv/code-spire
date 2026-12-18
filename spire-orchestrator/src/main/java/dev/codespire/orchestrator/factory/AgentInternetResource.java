package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What a repository's agent may open on the internet, on the repository's Factory tab ({@link AgentInternetSettings}). */
@Path("/api/repositories/{repository}/factory/internet")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AgentInternetResource {

    @Inject
    AgentInternetSettings settings;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    SecurityIdentity identity;

    /** @param mode {@code installed}, {@code off}, {@code hosts} or {@code open} */
    public record View(long revision, String mode, List<String> hosts, String updatedBy, Instant updatedAt) {
        static View of(AgentInternetSettings.Settings saved) {
            AgentInternet setting = saved.setting();
            return new View(saved.revision(), AgentInternetSettings.wire(setting),
                    setting == null ? List.of() : setting.hosts(), saved.updatedBy(), saved.updatedAt());
        }
    }

    @GET
    public View get(@PathParam("repository") UUID repository) {
        repositories.get(repository).orElseThrow(NotFoundException::new);
        return View.of(settings.get(repository));
    }

    @PUT
    public View save(@PathParam("repository") UUID repository, AgentInternetSettings.Input input) {
        String actor = OidcSubjects.of(identity);
        if (actor.isBlank()) {
            throw new ForbiddenException("A verified operator identity is required");
        }
        try {
            return View.of(settings.save(repository, input, actor));
        } catch (AgentInternetSettings.Refused refused) {
            int status = switch (refused.reason()) {
                case "repository_unknown" -> 404;
                case "agent_internet_changed" -> 409;
                default -> 400;
            };
            throw new WebApplicationException(Response.status(status).type(MediaType.APPLICATION_JSON)
                    .entity(Map.of("reason", refused.reason())).build());
        }
    }
}
