package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class WorkItemRepositoryResourceTest extends WorkFixture {
    private static final String ENDPOINT = "/api/work-items/repositories";
    private final UUID disabled = UUID.randomUUID();
    private final UUID withoutSource = UUID.randomUUID();

    @Test @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void viewerCanListChoicesButCannotReadSourceSettings() throws Exception {
        assertChoices();
        given().get("/api/work-sources").then().statusCode(403);
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void administratorGetsTheSameChoices() throws Exception {
        assertChoices();
    }

    private void assertChoices() throws Exception {
        String slug = scope.substring(scope.indexOf('/') + 1);
        executeWith("""
                INSERT INTO repository (id, scm_type, forge_origin, workspace, slug, enabled)
                VALUES (?, 'gitlab', 'https://gitlab.example', 'TEST-work', ?, false),
                       (?, 'github', 'https://github.example', 'TEST-work', ?, true)
                """, disabled, slug, withoutSource, slug);
        // A second tracker project on the fixture repository and the only source on its namesake.
        executeWith("""
                INSERT INTO work_source (id, name, type, origin, external_project_id, external_scope,
                                         repository_id, account_id, enabled)
                SELECT ?, 'TEST-extra', type, origin, '20002', 'TEST-work/extra', ?, account_id, true
                FROM work_source WHERE id = ?
                """, UUID.randomUUID(), repository, source);
        executeWith("""
                INSERT INTO work_source (id, name, type, origin, external_project_id, external_scope,
                                         repository_id, account_id, enabled)
                SELECT ?, 'TEST-disabled', type, origin, external_project_id, external_scope, ?, account_id, false
                FROM work_source WHERE id = ?
                """, UUID.randomUUID(), disabled, source);

        JsonNode response = mapper.readTree(given().queryParam("repo", repository.toString())
                .queryParam("status", "suspended").queryParam("limit", 1).queryParam("offset", 10)
                .get(ENDPOINT).then().statusCode(200).extract().asString());
        assertTrue(response.isArray());
        var actual = mapper.createArrayNode();
        for (JsonNode choice : response) {
            if (slug.equals(choice.path("slug").asText())) actual.add(choice);
        }
        var expected = mapper.createArrayNode();
        expected.addObject().put("key", repository.toString()).put("workspace", "TEST-work")
                .put("slug", slug).put("providerType", "github");
        expected.addObject().put("key", disabled.toString()).put("workspace", "TEST-work")
                .put("slug", slug).put("providerType", "gitlab");
        assertEquals(expected, actual);
    }

    @AfterEach
    void cleanChoices() throws SQLException {
        execute("DELETE FROM work_source WHERE repository_id = ?", disabled);
        executeWith("DELETE FROM repository WHERE id IN (?, ?)", disabled, withoutSource);
    }
}
