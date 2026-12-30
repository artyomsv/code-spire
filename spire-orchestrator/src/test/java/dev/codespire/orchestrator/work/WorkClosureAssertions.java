package dev.codespire.orchestrator.work;

import io.restassured.path.json.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

/** The dashboard reads of a repository with one synthetic item after its ticket closes. */
final class WorkClosureAssertions {
    private WorkClosureAssertions() {}

    private static JsonPath list(UUID repository, String statuses) {
        return given().queryParam("repo", repository.toString()).queryParam("status", statuses)
                .get("/api/work-items").then().statusCode(200).extract().jsonPath();
    }

    static void finished(UUID repository, String id, String phase) {
        var page = list(repository, "completed,retired");
        assertEquals(Map.of("all", 1, "completed", 1), page.getMap("counts"));
        assertEquals(List.of(id), page.getList("items.id"));
        assertEquals(phase, page.getString("items[0].phase"));
        assertEquals("completed", page.getString("items[0].workflowStatus"));
        assertEquals("ticket_closed_externally", page.getString("items[0].reason"));
        assertEquals(0, list(repository, "waiting_approval,awaiting_input,suspended").getInt("total"));
        assertEquals(0, list(repository, "stopped,failed,capability_unavailable").getInt("total"));

        var detail = given().get("/api/work-items/" + id).then().statusCode(200).extract().jsonPath();
        assertEquals(phase, detail.getString("phase"));
        assertEquals("completed", detail.getString("workflowStatus"));
        assertEquals("ticket_closed_externally", detail.getString("reason"));
        assertNull(detail.get("gate"));
        assertNull(detail.get("limitStop"));
        assertTrue(detail.getList("events.type").contains("TICKET_CLOSED_EXTERNALLY"));
    }
}
