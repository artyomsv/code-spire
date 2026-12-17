package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

/** The sites a run asked its proxies for, so a person sees what to add to a repository's list. */
@Path("/api/runs")
@Produces(MediaType.APPLICATION_JSON)
public class RunSitesResource {

    /** What the run worker keeps of one proxy's log (ProxyLogParser.MAX_ATTEMPTS): the first ones. */
    static final int KEPT_PER_PROXY = 256;

    @Inject
    FactoryRunProjection runs;

    @Inject
    RunEgressRecords records;

    /**
     * @param source  {@code model} for the agent's own service, {@code web} for what it opened under the repository's setting
     * @param outcome {@code opened}, {@code refused} or {@code unreached}
     */
    public record Site(String host, int port, String source, String outcome) {
    }

    /** @param cut whether the run asked for more than was kept */
    public record View(List<Site> sites, boolean cut) {
    }

    @GET
    @Path("/{runId:.+}/sites")
    @RolesAllowed({"spire-viewer", "spire-admin"})
    public View sites(@PathParam("runId") String runId) {
        if (!runs.exists(runId)) {
            throw new NotFoundException("no such run: " + runId);
        }
        List<RunResult.EgressAttempt> seen = records.of(runId);
        return new View(seen.stream().map(RunSitesResource::site).toList(),
                List.of(RunResult.EgressAttempt.MODEL, RunResult.EgressAttempt.WEB).stream().anyMatch(source ->
                        seen.stream().filter(attempt -> attempt.source().equals(source)).count() >= KEPT_PER_PROXY));
    }

    private static Site site(RunResult.EgressAttempt attempt) {
        String outcome = !attempt.allowed() ? "refused" : attempt.unreached() ? "unreached" : "opened";
        return new Site(attempt.host(), attempt.port(), attempt.source(), outcome);
    }
}
