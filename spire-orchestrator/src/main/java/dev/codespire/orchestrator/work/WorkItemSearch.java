package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.SearchText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the items whose ticket number, title or label names have the searched words (artyomsv/code-spire#644, ADR-043).
 *
 * <p>Titles and labels are encrypted, so the database cannot match them: they are decrypted here, on the snapshot of the
 * list, and dropped. The words never reach the database, an exception or a log line. Titles and labels come through
 * {@link WorkItemTitles}, so what the screens hide cannot be found.
 */
@ApplicationScoped
class WorkItemSearch {
    /** Items decrypted at a time, so the texts of a long list are never in memory together. */
    static final int BATCH = 500;

    /** An item that the filters select. */
    record Candidate(String id, String issueKey) {
    }

    @Inject
    WorkItemTitles titles;

    /** The ids of the candidates that have the words, in the order given. */
    List<String> matching(Connection c, List<Candidate> candidates, SearchText words) throws SQLException {
        List<String> matching = new ArrayList<>();
        for (int from = 0; from < candidates.size(); from += BATCH) {
            List<Candidate> batch = candidates.subList(from, Math.min(from + BATCH, candidates.size()));
            Set<String> found = found(c, batch, words);
            batch.stream().map(Candidate::id).filter(found::contains).forEach(matching::add);
        }
        return matching;
    }

    /** The cheapest look first: only what the number did not find is decrypted. */
    private Set<String> found(Connection c, List<Candidate> batch, SearchText words) throws SQLException {
        Set<String> found = new HashSet<>();
        for (Candidate candidate : batch) if (words.isInNumber(candidate.issueKey())) found.add(candidate.id());
        List<String> untitled = without(found, batch);
        if (untitled.isEmpty()) return found;
        for (Map.Entry<String, String> title : titles.read(c, untitled).entrySet()) {
            if (words.isIn(title.getValue())) found.add(title.getKey());
        }
        List<String> unlabelled = without(found, batch);
        if (unlabelled.isEmpty()) return found;
        for (Map.Entry<String, Set<String>> names : titles.labels(c, unlabelled).entrySet()) {
            if (names.getValue().stream().anyMatch(words::isIn)) found.add(names.getKey());
        }
        return found;
    }

    private static List<String> without(Set<String> found, List<Candidate> batch) {
        return batch.stream().map(Candidate::id).filter(id -> !found.contains(id)).toList();
    }
}
