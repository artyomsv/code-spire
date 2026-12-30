package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.worksource.TicketTitle;
import dev.codespire.worksource.WorkPage;
import dev.codespire.worksource.WorkSource;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubListedIssuesTest extends GitHubWorkSourceFixture {
    @Test void changesIncludeClosedIssuesAndExcludePullRequestsAcrossPages() {
        String page = "/repos/" + scope + "/issues?state=all&sort=created&direction=asc&per_page=100&page=";
        ObjectNode pull = ticket().put("state", "closed");
        pull.putObject("pull_request");
        String since = "&since=2026-12-24T10:00:00Z";
        api.stubFor(get(urlEqualTo(page + 1 + since)).willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())
                .withHeader("Link", "<" + api.baseUrl() + page + 2 + since + ">; rel=\"next\"")));
        api.stubFor(get(urlEqualTo(page + 2 + since)).willReturn(okJson(mapper.createArrayNode()
                .add(pull).add(ticket().put("state", "closed").put("number", 43).put("id", 50002)).toString())));
        Instant changed = Instant.parse("2026-12-24T10:00:00.987Z");
        WorkPage<WorkSource.ListedIssue> first = source.listedIssues(null, changed);
        TicketTitle title = new TicketTitle("TEST-ticket", Instant.parse("2026-09-13T12:00:00Z"));
        assertEquals(List.of(WorkSource.ListedIssue.known(issue, Set.of("TEST-suggest")).titled(title)), first.items());
        assertNotNull(first.nextCursor());
        WorkPage<WorkSource.ListedIssue> second = source.listedIssues(first.nextCursor(), changed);
        assertEquals(1, second.items().size());
        assertEquals("43", second.items().getFirst().issue().issueKey());
        assertNull(second.nextCursor());
    }

    @Test void listEvidenceDistinguishesEmptyAndCompleteFromUnknownWithoutReadingIssues() {
        var empty = ticket();
        empty.putArray("labels");
        var missing = ticket();
        missing.remove("labels");
        var malformed = ticket();
        malformed.withArray("labels").addObject().put("name", 42);
        var blank = ticket();
        blank.putArray("labels").add(" ");
        var duplicate = ticket();
        duplicate.putArray("labels").add("TEST-unmapped").addObject().put("name", "TEST-unmapped");
        var values = mapper.createArrayNode().add(empty).add(ticket()).add(missing).add(malformed)
                .add(duplicate).add(blank).add(ticket().putNull("labels")).add(ticket().put("labels", "TEST-label"));
        api.stubFor(get(urlEqualTo(listing(1))).willReturn(okJson(values.toString())));

        var items = source.listedIssues(null).items();
        assertEquals(8, items.size());
        assertEquals(issue, items.getFirst().issue());
        assertEquals(Set.of(), items.getFirst().completeLabels().orElseThrow());
        assertEquals(Set.of("TEST-suggest"), items.get(1).completeLabels().orElseThrow());
        for (var item : items.subList(2, items.size())) assertTrue(item.completeLabels().isEmpty());
        api.verify(1, getRequestedFor(urlEqualTo(listing(1))));
        api.verify(0, getRequestedFor(urlEqualTo(path)));
    }

    @Test void theListGivesTheTitleAlsoWhenItsLabelsAreUnknown() {
        ObjectNode unlabelled = ticket().put("title", "TEST-listed title");
        unlabelled.remove("labels");
        ObjectNode untitled = ticket();
        untitled.remove("title");
        ArrayNode values = mapper.createArrayNode().add(ticket().put("title", "TEST-first title")).add(unlabelled)
                .add(untitled).add(ticket().put("title", 42));
        api.stubFor(get(urlEqualTo(listing(1))).willReturn(okJson(values.toString())));

        List<WorkSource.ListedIssue> items = source.listedIssues(null).items();
        Instant changed = Instant.parse("2026-09-13T12:00:00Z");
        assertEquals(new TicketTitle("TEST-first title", changed), items.get(0).title());
        assertEquals(new TicketTitle("TEST-listed title", changed), items.get(1).title());
        assertNull(items.get(2).title());
        assertNull(items.get(3).title());
        api.verify(0, getRequestedFor(urlEqualTo(path)));
    }

    @Test void aReadTicketGivesItsTitleWithTheTimeOfItsLastChange() {
        WorkSource.Fetch.Found found = assertInstanceOf(WorkSource.Fetch.Found.class, source.fetch(issue));
        assertEquals(new TicketTitle("TEST-ticket", Instant.parse("2026-09-13T12:00:00Z")), found.ticket().observedTitle());
    }
}
