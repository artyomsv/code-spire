package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardFindingQueries.FileFindings;
import dev.codespire.orchestrator.dashboard.DashboardFindingQueries.SeverityCount;
import dev.codespire.orchestrator.dashboard.DashboardQueries.AuthorUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Bucket;
import dev.codespire.orchestrator.dashboard.DashboardQueries.CredentialUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.DayCount;
import dev.codespire.orchestrator.dashboard.DashboardQueries.KindUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.ModelUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.PullRequestUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.RepositoryUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Scope;
import dev.codespire.orchestrator.dashboard.DashboardQueries.TokenPoint;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Totals;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * The dashboard: what the reviewer and the factory used in one period, for the whole deployment or one repository.
 *
 * <p>Viewer-readable, like analytics and usage: it reports on reviews a viewer can already see, and it names a pool
 * member only by its label (never its key or account). The caps and each seat's limits stay on {@code /api/usage},
 * which the dashboard reads beside this one, because they are the deployment's whatever repository is picked.
 */
@Path("/api/dashboard")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"spire-viewer", "spire-admin"})
public class DashboardResource {

    /** The periods the dashboard offers, and the token chart's unit for each. */
    static final Map<String, Duration> PERIODS = Map.of(
            "24h", Duration.ofHours(24), "7d", Duration.ofDays(7), "30d", Duration.ofDays(30),
            "90d", Duration.ofDays(90));

    /** The review calendar always covers twenty weeks, whatever the period. */
    static final int CALENDAR_DAYS = 140;

    private static final String SUBSCRIPTION = "SUBSCRIPTION";
    private static final String DEFAULT_PERIOD = "30d";

    static final int AUTHOR_LIMIT = 8;
    static final int FILE_LIMIT = 6;
    static final int PULL_REQUEST_LIMIT = 50;

    public record Period(String name, Instant from, Instant to, Bucket bucket) {
    }

    public record ScopeView(String providerType, String workspace, String slug) {
    }

    /** {@code kind} is {@code seat}, {@code key}, or null when the charge named no pool member. */
    public record Credential(String label, String kind, long calls, long tokens, long apiMillicents,
                             long listMillicents) {
    }

    public record Calendar(String from, String to, List<DayCount> days) {
    }

    public record Dashboard(Instant asOf, Period period, ScopeView scope, List<RepositoryUse> repositories,
                            Totals totals, Totals previous, List<TokenPoint> tokens, List<ModelUse> models,
                            List<KindUse> kinds, List<Credential> credentials, Calendar calendar,
                            List<Long> roundsPerReview, List<AuthorUse> authors, List<SeverityCount> severities,
                            List<FileFindings> files, List<PullRequestUse> pullRequests) {
    }

    @Inject
    DashboardQueries queries;

    @Inject
    DashboardFindingQueries findings;

    @GET
    public Dashboard read(@QueryParam("period") String period, @QueryParam("provider") String provider,
                          @QueryParam("workspace") String workspace, @QueryParam("slug") String slug) {
        Instant now = Instant.now();
        Period p = period(period, now);
        Scope scope = scope(provider, workspace, slug);
        Instant previousFrom = p.from().minus(Duration.between(p.from(), p.to()));
        return new Dashboard(now, p, scope.all() ? null : new ScopeView(provider, workspace, slug),
                queries.repositories(p.from(), p.to()),
                queries.totals(p.from(), p.to(), scope),
                queries.totals(previousFrom, p.from(), scope),
                queries.tokensOverTime(p.from(), p.to(), scope, p.bucket()),
                queries.models(p.from(), p.to(), scope),
                queries.kinds(p.from(), p.to(), scope),
                credentials(p, scope),
                calendar(now, scope),
                queries.roundsPerReview(p.from(), p.to(), scope),
                queries.authors(p.from(), p.to(), scope, AUTHOR_LIMIT),
                findings.severities(p.from(), p.to(), scope),
                findings.files(p.from(), p.to(), scope, FILE_LIMIT),
                scope.all() ? List.of() : queries.pullRequests(p.from(), p.to(), scope, PULL_REQUEST_LIMIT));
    }

    static Period period(String name, Instant now) {
        String chosen = isBlank(name) ? DEFAULT_PERIOD : name;
        Duration length = PERIODS.get(chosen);
        if (length == null) {
            throw new BadRequestException("Unknown period '" + chosen + "'; use one of 24h, 7d, 30d or 90d");
        }
        Bucket bucket = length.compareTo(Duration.ofDays(1)) <= 0 ? Bucket.HOUR : Bucket.DAY;
        return new Period(chosen, now.minus(length), now, bucket);
    }

    /** All three or none: a workspace without its forge could name two repositories. */
    static Scope scope(String provider, String workspace, String slug) {
        boolean none = isBlank(provider) && isBlank(workspace) && isBlank(slug);
        if (none) {
            return Scope.ALL;
        }
        if (isBlank(provider) || isBlank(workspace) || isBlank(slug)) {
            throw new BadRequestException("A repository needs provider, workspace and slug together");
        }
        return new Scope(provider, workspace, slug);
    }

    private List<Credential> credentials(Period p, Scope scope) {
        return queries.credentials(p.from(), p.to(), scope).stream().map(DashboardResource::credential).toList();
    }

    private static Credential credential(CredentialUse use) {
        return new Credential(use.label(), credentialKind(use.authMode()), use.calls(), use.tokens(),
                use.apiMillicents(), use.listMillicents());
    }

    private static String credentialKind(String authMode) {
        if (authMode == null) {
            return null;
        }
        return SUBSCRIPTION.equals(authMode) ? "seat" : "key";
    }

    private Calendar calendar(Instant now, Scope scope) {
        Instant today = now.truncatedTo(ChronoUnit.DAYS);
        Instant from = today.minus(CALENDAR_DAYS - 1L, ChronoUnit.DAYS);
        List<DayCount> days = queries.roundsPerDay(from, now, scope);
        return new Calendar(from.toString().substring(0, 10), today.toString().substring(0, 10), days);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
