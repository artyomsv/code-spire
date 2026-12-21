package dev.codespire.orchestrator.work;

import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

@Path("/api/work-items/repositories")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class WorkItemRepositoryResource {
    @Inject DataSource dataSource;

    /** {@code forgeHost} tells apart two repositories of one name on two instances of the same forge type. */
    public record Choice(String key, String workspace, String slug, String providerType, String forgeHost) {}

    @GET
    public List<Choice> list() {
        String sql = """
                SELECT r.id, r.workspace, r.slug, r.scm_type, r.forge_origin
                FROM repository r
                WHERE EXISTS (SELECT 1 FROM work_source s WHERE s.repository_id = r.id)
                ORDER BY r.workspace, r.slug, r.scm_type, r.forge_origin, r.id
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rows = ps.executeQuery()) {
            List<Choice> choices = new ArrayList<>();
            while (rows.next()) {
                choices.add(new Choice(rows.getString("id"), rows.getString("workspace"),
                        rows.getString("slug"), rows.getString("scm_type"),
                        hostOf(rows.getString("forge_origin"))));
            }
            return choices;
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    /** The host, with its port when the origin names one, and nothing else of the origin. */
    private static String hostOf(String origin) {
        URI uri = URI.create(origin);
        return uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
    }
}
