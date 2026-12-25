package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.SearchText;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the search decrypts, and in which portions, with stand-ins for the two encrypted reads. */
class WorkItemSearchTest {
    private final List<Integer> titleReads = new ArrayList<>();
    private final List<Integer> labelReads = new ArrayList<>();

    @Test
    void aLongListIsReadInPortionsAndKeepsItsOrder() throws Exception {
        int count = 2 * WorkItemSearch.BATCH + 1;
        String last = "TEST-id-" + (count - 1);
        WorkItemSearch search = search(Map.of(last, "TEST needle", "TEST-id-0", "TEST needle"),
                Map.of("TEST-id-" + WorkItemSearch.BATCH, Set.of("TEST-needle")));

        List<String> found = search.matching(null, candidates(count), SearchText.parse("needle"));

        assertEquals(List.of("TEST-id-0", "TEST-id-" + WorkItemSearch.BATCH, last), found);
        assertEquals(List.of(WorkItemSearch.BATCH, WorkItemSearch.BATCH, 1), titleReads);
        assertEquals(List.of(WorkItemSearch.BATCH - 1, WorkItemSearch.BATCH), labelReads, "a found title needs no labels");
    }

    @Test
    void anItemFoundByItsNumberIsNotDecrypted() throws Exception {
        List<String> found = search(Map.of(), Map.of()).matching(null, candidates(3), SearchText.parse("test-key"));

        assertEquals(3, found.size());
        assertEquals(List.of(), titleReads);
        assertEquals(List.of(), labelReads);
    }

    private static List<WorkItemSearch.Candidate> candidates(int count) {
        return IntStream.range(0, count).mapToObj(n -> new WorkItemSearch.Candidate("TEST-id-" + n, "TEST-key-" + n)).toList();
    }

    private WorkItemSearch search(Map<String, String> stored, Map<String, Set<String>> names) {
        WorkItemSearch search = new WorkItemSearch();
        search.titles = new WorkItemTitles() {
            @Override
            Map<String, String> read(Connection c, Collection<String> ids) {
                titleReads.add(ids.size());
                return of(stored, ids);
            }

            @Override
            Map<String, Set<String>> labels(Connection c, Collection<String> ids) {
                labelReads.add(ids.size());
                return of(names, ids);
            }
        };
        return search;
    }

    private static <T> Map<String, T> of(Map<String, T> all, Collection<String> ids) {
        Map<String, T> asked = new HashMap<>(all);
        asked.keySet().retainAll(ids);
        return asked;
    }
}
