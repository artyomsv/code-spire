package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardResource.ScopeView;
import dev.codespire.orchestrator.provider.ProviderClients;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Turns the scope a request names into the one the dashboard reads, and names it back for the page. */
@ApplicationScoped
public class DashboardScopes {

    static final String UNKNOWN_REPOSITORY = "No repository has that id; pick one from the repository list";

    /**
     * Registrations an address by coordinates may now mean: same forge kind and coordinates, and no row left unlinked
     * under them, so the history bridge has moved all of it to the registration. Bound: type, workspace, slug.
     */
    private static final String LINKED_REGISTRATIONS = """
            SELECT r.id, r.forge_origin FROM repository r
             WHERE r.scm_type = ? AND r.workspace = ? AND r.slug = ?
               AND NOT EXISTS (SELECT 1 FROM review_status s WHERE s.repository_id IS NULL
                                  AND s.provider_type = r.scm_type AND s.workspace = r.workspace AND s.slug = r.slug)
               AND NOT EXISTS (SELECT 1 FROM factory_run f WHERE f.repository_id IS NULL
                                  AND f.provider_type = r.scm_type AND f.workspace = r.workspace AND f.slug = r.slug)
            """;

    /**
     * A registration a viewer may name: one with a review or a run, the activity this read reports. The registry
     * itself is an admin's (RepositoryResource), so a viewer asking for an id with no activity learns nothing, not even
     * that it exists. Bound: the id, then whether the caller is an admin.
     */
    private static final String VISIBLE_REPOSITORY = """
            SELECT scm_type, forge_origin, workspace, slug FROM repository r
             WHERE r.id = CAST(? AS uuid)
               AND (? OR EXISTS (SELECT 1 FROM review_status s WHERE s.repository_id = r.id)
                      OR EXISTS (SELECT 1 FROM factory_run f WHERE f.repository_id = r.id))
            """;

    private record Registration(String id, String origin) {
    }

    /**
     * An address saved while a repository was unregistered keeps meaning it after the history bridge links its rows:
     * coordinates that now name exactly one linked registration (of the same origin, when the address gives one) read
     * that registration. Anything else is read as given.
     */
    public DashboardScope resolve(Connection connection, DashboardScope scope) throws SQLException {
        if (scope.all() || scope.repositoryId() != null) {
            return scope;
        }
        List<Registration> matches = new ArrayList<>();
        for (Registration r : linked(connection, scope)) {
            if (scope.origin() == null || r.origin().equals(canonical(scope.providerType(), scope.origin()))) {
                matches.add(r);
            }
        }
        return matches.size() == 1 ? DashboardScope.registered(matches.getFirst().id()) : scope;
    }

    /** Names the scope for the page; a registration id is read back to its origin and coordinates. */
    public ScopeView view(Connection connection, DashboardScope scope, boolean admin) throws SQLException {
        if (scope.all()) {
            return null;
        }
        if (scope.repositoryId() == null) {
            return new ScopeView(null, scope.origin(), scope.providerType(), scope.workspace(), scope.slug());
        }
        try (PreparedStatement ps = connection.prepareStatement(VISIBLE_REPOSITORY)) {
            ps.setString(1, scope.repositoryId());
            ps.setBoolean(2, admin);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundException(Response.status(Response.Status.NOT_FOUND).entity(UNKNOWN_REPOSITORY)
                            .type(MediaType.TEXT_PLAIN).build());
                }
                return new ScopeView(scope.repositoryId(), rs.getString("forge_origin"), rs.getString("scm_type"),
                        rs.getString("workspace"), rs.getString("slug"));
            }
        }
    }

    private static List<Registration> linked(Connection connection, DashboardScope scope) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(LINKED_REGISTRATIONS)) {
            ps.setString(1, scope.providerType());
            ps.setString(2, scope.workspace());
            ps.setString(3, scope.slug());
            return DashboardQueries.rows(ps, rs -> new Registration(rs.getString("id"), rs.getString("forge_origin")));
        }
    }

    /** A pull request address's origin in the registry's form (GitHub's web host is registered as its API host). */
    private static String canonical(String providerType, String origin) {
        try {
            return ProviderClients.repositoryForgeOrigin(providerType, origin);
        } catch (IllegalArgumentException unreadable) {
            return origin;
        }
    }
}
