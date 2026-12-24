package dev.codespire.worksource.github;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubListedIssuesTest extends GitHubWorkSourceFixture {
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
        var unlabelled = ticket().put("title", "TEST-listed title");
        unlabelled.remove("labels");
        var untitled = ticket();
        untitled.remove("title");
        var values = mapper.createArrayNode().add(ticket().put("title", "TEST-first title")).add(unlabelled)
                .add(untitled).add(ticket().put("title", 42));
        api.stubFor(get(urlEqualTo(listing(1))).willReturn(okJson(values.toString())));

        var items = source.listedIssues(null).items();
        assertEquals("TEST-first title", items.get(0).title());
        assertEquals("TEST-listed title", items.get(1).title());
        assertNull(items.get(2).title());
        assertNull(items.get(3).title());
        api.verify(0, getRequestedFor(urlEqualTo(path)));
    }
}
