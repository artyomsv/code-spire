package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardFindingQueries.FileFindings;
import dev.codespire.orchestrator.dashboard.DashboardFindingQueries.SeverityCount;
import dev.codespire.orchestrator.dashboard.DashboardAuthorQueries.AuthorUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Bucket;
import dev.codespire.orchestrator.dashboard.DashboardQueries.CredentialUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.DayCount;
import dev.codespire.orchestrator.dashboard.DashboardQueries.KindUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.ModelUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.PullRequestUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Read;
import dev.codespire.orchestrator.dashboard.DashboardQueries.RepositoryUse;
import dev.codespire.orchestrator.dashboard.DashboardQueries.TokenPoint;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Totals;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Window;
import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import dev.codespire.orchestrator.security.OperatorRoles;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The dashboard: what the reviewer and the factory used in one period, for the whole deployment or one repository.
 *
 * <p>Viewer-readable, like usage: it reports on reviews a viewer can already see, and it names a pool
 * member only by its label (never its key or account). The caps and each seat's limits stay on {@code /api/usage},
 * which the dashboard reads beside this one, because they are the deployment's whatever repository is picked. Every
 * figure of one response comes from one snapshot ({@link ReadSnapshot}).
 */
@Path("/api/dashboard")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({OperatorRoles.VIEWER, OperatorRoles.ADMIN})
public class DashboardResource {

    /** The periods the dashboard offers. */
    static final Map<String, Duration> PERIODS = Map.of(
            "24h", Duration.ofHours(24), "7d", Duration.ofDays(7), "30d", Duration.ofDays(30),
            "90d", Duration.ofDays(90));

    /** The review calendar always covers twenty weeks, whatever the period. */
    static final int CALENDAR_DAYS = 140;

    static final String UNKNOWN_PERIOD = "Unknown period; use one of 24h, 7d, 30d or 90d";
    static final String PARTIAL_SCOPE = "A repository needs provider, workspace and slug together";
    static final String BAD_REPOSITORY_ID = "The repository parameter must be a repository id (a UUID)";
    static final String BAD_ORIGIN = "origin must be an http or https origin such as https://forge.example";

    static final String MIXED_SCOPE = "Name a repository by its id or by provider, workspace and slug, not both";

    private static final String DEFAULT_PERIOD = "30d";

    static final int AUTHOR_LIMIT = 8;
    private static final String ADMIN = "spire-admin";
    static final int FILE_LIMIT = 6;
    static final int PULL_REQUEST_LIMIT = 50;

    public record Period(String name, Instant from, Instant to, Bucket bucket) {
    }

    /**
     * The repository a response covers: a registration with its origin and coordinates, or (for rows recorded before
     * registration) coordinates alone, with {@code repositoryId} and {@code forgeOrigin} null.
     */
    public record ScopeView(String repositoryId, String forgeOrigin, String providerType, String workspace,
                            String slug) {
    }

    /**
     * The query parameters that pick a repository; all null for the whole deployment. {@code origin} goes with the
     * coordinates of an unregistered repository, whose rows two forges may share.
     */
    public static class ScopeParams {

        @QueryParam("repository")
        String repository;

        @QueryParam("provider")
        String provider;

        @QueryParam("workspace")
        String workspace;

        @QueryParam("slug")
        String slug;

        @QueryParam("origin")
        String origin;

        String repository() {
            return repository;
        }

        String provider() {
            return provider;
        }

        String workspace() {
            return workspace;
        }

        String slug() {
            return slug;
        }

        String origin() {
            return origin;
        }
    }

    /**
     * {@code kind} is {@code seat}, {@code key}, or null when the call was paid by no pool member. {@code ref} tells
     * apart two members that held one label; {@code retired} marks one that was erased.
     */
    public record Credential(String ref, String label, boolean retired, String kind, long calls, long tokens,
                             long apiMillicents, long listMillicents, long unpriced, long unlisted) {
    }

    public record Calendar(String from, String to, List<DayCount> days) {
    }

    /** {@code authors} is null for a viewer: per-author activity is performance data, an admin's to read (ADR-027). */
    public record Dashboard(Instant asOf, Period period, ScopeView scope, List<RepositoryUse> repositories,
                            Totals totals, Totals previous, List<TokenPoint> tokens, List<ModelUse> models,
                            List<KindUse> kinds, List<Credential> credentials, Calendar calendar,
                            List<Long> roundsPerReview, List<AuthorUse> authors, List<SeverityCount> severities,
                            List<FileFindings> files, List<PullRequestUse> pullRequests) {
    }

    @Inject
    ReadSnapshot snapshot;

    @Inject
    DashboardQueries queries;

    @Inject
    DashboardFindingQueries findings;

    @Inject
    DashboardAuthorQueries authorQueries;

    @Inject
    DashboardScopes scopes;

    @Inject
    SecurityIdentity identity;

    @GET
    public Dashboard read(@QueryParam("period") String period, @BeanParam ScopeParams repository) {
        Instant now = Instant.now();
        Period p = period(period, now);
        DashboardScope scope = scope(repository);
        return snapshot.read(connection -> assemble(connection, p, scopes.resolve(connection, scope)));
    }

    private Dashboard assemble(Connection connection, Period p, DashboardScope scope) throws SQLException {
        Read current = new Read(connection, new Window(p.from(), p.to(), scope));
        Read previous = new Read(connection, new Window(p.from().minus(Duration.between(p.from(), p.to())), p.from(),
                scope));
        return new Dashboard(p.to(), p, scopes.view(connection, scope, identity.hasRole(ADMIN)),
                queries.repositories(current), queries.totals(current), queries.totals(previous),
                queries.tokensOverTime(current, p.bucket()), queries.models(current), queries.kinds(current),
                queries.credentials(current).stream().map(DashboardResource::credential).toList(),
                calendar(connection, p.to(), scope), queries.roundsPerReview(current),
                authors(current), findings.severities(current),
                findings.files(current, FILE_LIMIT),
                scope.all() ? List.of() : queries.pullRequests(current, PULL_REQUEST_LIMIT));
    }

    /** The author ranking, for an admin only; a viewer's response carries none (ADR-027, docs/SECURITY.md). */
    private List<AuthorUse> authors(Read read) throws SQLException {
        return identity.hasRole(ADMIN) ? authorQueries.authors(read, AUTHOR_LIMIT) : null;
    }

    static Period period(String name, Instant now) {
        String chosen = isBlank(name) ? DEFAULT_PERIOD : name;
        Duration length = PERIODS.get(chosen);
        if (length == null) {
            throw badRequest(UNKNOWN_PERIOD);
        }
        Bucket bucket = length.compareTo(Duration.ofDays(1)) <= 0 ? Bucket.HOUR : Bucket.DAY;
        return new Period(chosen, now.minus(length), now, bucket);
    }

    /**
     * A registered repository by its id, or an unregistered one by all three coordinates (and its origin when it has
     * one), or none: a workspace without its forge could name two repositories.
     */
    static DashboardScope scope(ScopeParams params) {
        boolean noCoordinates = isBlank(params.provider()) && isBlank(params.workspace()) && isBlank(params.slug())
                && isBlank(params.origin());
        if (!isBlank(params.repository())) {
            if (!noCoordinates) {
                throw badRequest(MIXED_SCOPE);
            }
            return DashboardScope.registered(repositoryId(params.repository()));
        }
        if (noCoordinates) {
            return DashboardScope.ALL;
        }
        if (isBlank(params.provider()) || isBlank(params.workspace()) || isBlank(params.slug())) {
            throw badRequest(PARTIAL_SCOPE);
        }
        return new DashboardScope(params.provider(), params.workspace(), params.slug(), null, origin(params.origin()));
    }

    /** The forge of an unregistered repository, spelled as the rows' origins are; none when not given. */
    private static String origin(String value) {
        if (isBlank(value)) {
            return null;
        }
        String origin = DashboardScope.canonicalOrigin(value);
        if (origin == null) {
            throw badRequest(BAD_ORIGIN);
        }
        return origin;
    }

    private static String repositoryId(String value) {
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            throw badRequest(BAD_REPOSITORY_ID);
        }
    }

    /** A 400 whose body says what to send. It never repeats the input, which may be anything a person pasted. */
    private static BadRequestException badRequest(String message) {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(message)
                .type(MediaType.TEXT_PLAIN).build());
    }

    private static Credential credential(CredentialUse use) {
        return new Credential(use.ref(), use.label(), use.retired(), credentialKind(use), use.calls(), use.tokens(),
                use.apiMillicents(), use.listMillicents(), use.unpriced(), use.unlisted());
    }

    private static String credentialKind(CredentialUse use) {
        if (use.seat()) {
            return "seat";
        }
        return use.label() == null ? null : "key";
    }

    private Calendar calendar(Connection connection, Instant now, DashboardScope scope) throws SQLException {
        Instant today = now.truncatedTo(ChronoUnit.DAYS);
        Instant from = today.minus(CALENDAR_DAYS - 1L, ChronoUnit.DAYS);
        List<DayCount> days = queries.roundsPerDay(new Read(connection, new Window(from, now, scope)));
        return new Calendar(from.toString().substring(0, 10), today.toString().substring(0, 10), days);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
