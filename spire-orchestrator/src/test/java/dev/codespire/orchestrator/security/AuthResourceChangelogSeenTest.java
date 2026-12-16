package dev.codespire.orchestrator.security;

import dev.codespire.orchestrator.operator.OperatorDirectory;
import dev.codespire.orchestrator.operator.ReleaseVersion;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The last changelog version each operator saw: read through {@code /api/me}, written by
 * {@code PUT /api/me/changelog-seen}, on the real table. {@code @TestSecurity} yields no JWT, so the
 * subject is the principal name.
 */
@QuarkusTest
class AuthResourceChangelogSeenTest {

    private static final String OPERATOR = "TEST-SUBJECT-CHANGELOG-OPERATOR";

    @Inject
    DataSource dataSource;

    /**
     * A fresh row for the operator, written here rather than by a session probe: the probe skips a
     * sighting it made within the last 60 s ({@link RecentOperatorSightings}), so after the delete it
     * would leave the row missing and every PUT would store nothing.
     */
    @BeforeEach
    void freshRow() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement delete = c.prepareStatement("DELETE FROM operator_seen WHERE oidc_subject LIKE 'TEST-SUBJECT-CHANGELOG-%'");
             PreparedStatement insert = c.prepareStatement("INSERT INTO operator_seen (oidc_subject) VALUES (?)")) {
            delete.executeUpdate();
            insert.setString(1, OPERATOR);
            insert.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("could not prepare operator_seen", e);
        }
    }

    @Test
    @TestSecurity(user = OPERATOR, roles = "spire-viewer")
    void meCarriesTheStoredVersion() {
        given().when().get("/api/me").then().statusCode(200).body("changelogSeenVersion", is(""));

        put("0.2.18").then().statusCode(204);

        given().when().get("/api/me").then().statusCode(200).body("changelogSeenVersion", is("0.2.18"));
    }

    @Test
    @TestSecurity(user = OPERATOR, roles = "spire-viewer")
    void putStoresAVersion() {
        put("0.2.9").then().statusCode(204);
        put("0.2.10").then().statusCode(204);

        assertEquals("0.2.10", stored());
    }

    @Test
    @TestSecurity(user = OPERATOR, roles = "spire-viewer")
    void lowerVersionDoesNotReplaceHigher() {
        put("0.2.10").then().statusCode(204);
        put("0.2.9").then().statusCode(204);

        assertEquals("0.2.10", stored());
    }

    @Test
    @TestSecurity(user = OPERATOR, roles = "spire-viewer")
    void malformedVersionIs400() {
        put("0.2.18-rc1").then().statusCode(400);
        given().contentType("application/json").body("{}").when().put("/api/me/changelog-seen").then().statusCode(400);

        assertNull(stored());
    }

    @Test
    void anonymousCallerIsRefused() {
        put("0.2.18").then().statusCode(401);
    }

    @Test
    @TestSecurity(user = "TEST-SUBJECT-CHANGELOG-OUTSIDER", roles = "TEST-unrelated-role")
    void callerWithNoOperatorRoleIsRefused() {
        put("0.2.18").then().statusCode(403);
    }

    /** With authentication off (dev and test) the caller is anonymous: the PUT answers and stores nothing. */
    @Test
    void authOffStoresNothing() {
        RecordingDirectory directory = new RecordingDirectory();
        AuthResource resource = new AuthResource();
        resource.directory = directory;
        resource.identity = QuarkusSecurityIdentity.builder().setAnonymous(true).build();
        resource.authEnabled = false;

        assertEquals(204, resource.changelogSeen(new AuthResource.ChangelogSeen("0.2.18")).getStatus());
        assertEquals(List.of(), directory.marked);
    }

    private static io.restassured.response.Response put(String version) {
        return given().contentType("application/json").body("{\"version\":\"" + version + "\"}")
                .when().put("/api/me/changelog-seen");
    }

    private String stored() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT changelog_seen_version FROM operator_seen WHERE oidc_subject = ?")) {
            ps.setString(1, OPERATOR);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "NO ROW";
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not read operator_seen", e);
        }
    }

    /** Overrides every method the PUT can reach, so no database is opened (CLAUDE.md, saga fakes). */
    private static final class RecordingDirectory extends OperatorDirectory {
        final List<String> marked = new ArrayList<>();

        @Override
        public void markChangelogSeen(String subject, ReleaseVersion version) {
            marked.add(subject + "=" + version);
        }

        @Override
        public String changelogSeen(String subject) {
            return "";
        }
    }
}
