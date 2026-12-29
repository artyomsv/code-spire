package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Items whose tickets no list names, and passes that leave them to {@link WorkTitleRecheck}. */
abstract class WorkTitleRecheckFixture extends WorkItemTitleFixture {
    private static final Instant LONG_AGO = Instant.parse("1970-01-01T00:00:00Z");

    /** More items of the source with a title, the first one checked longest ago; gives the path of each ticket. */
    List<String> kept(int count) throws SQLException {
        List<String> paths = new ArrayList<>();
        for (int number = 101; number <= 100 + count; number++) {
            String id = copyItem(itemId);
            String stable = Integer.toString(50000 + number);
            executeWith("UPDATE work_item SET issue_id=?,issue_key=? WHERE id=?", stable, Integer.toString(number), id);
            try (Connection c = dataSource.getConnection()) {
                titles.refresh(c, Map.of(id, seen(TITLE, 0)));
            }
            checkedAt(id, number);
            String ticketPath = "/repos/" + scope + "/issues/" + number;
            answer(ticketPath, okJson(ticket().put("id", 50000 + number).put("number", number).toString()));
            paths.add(ticketPath);
        }
        return paths;
    }

    void checkedAt(String id, int second) throws SQLException {
        executeWith("UPDATE work_item SET title_checked_at=? WHERE id=?", Timestamp.from(LONG_AGO.plusSeconds(second)), id);
    }

    /** One whole pass over a list that names no ticket. */
    void pass() {
        lists(mapper.createArrayNode());
        forge.resetRequests();
        assertTrue(scanner.scan(source));
    }

    Map<String, String> shown() throws SQLException {
        List<String> ids = new ArrayList<>(extraItems);
        ids.add(itemId);
        try (Connection c = dataSource.getConnection()) {
            return titles.read(c, ids);
        }
    }

    int reads(String url) {
        return forge.findAll(getRequestedFor(urlEqualTo(url))).size();
    }

    void answer(String url, ResponseDefinitionBuilder response) {
        forge.stubFor(get(urlEqualTo(url)).willReturn(response));
    }
}
