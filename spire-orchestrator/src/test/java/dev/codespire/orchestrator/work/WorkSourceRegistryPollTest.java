package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSourceType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real switch the activity poll asks before it builds a client. The poller's own test replaces the registry, so
 * without this one a wrong answer here would stop Jira Cloud gate answers, or bring the forge requests back, with
 * every test green.
 */
class WorkSourceRegistryPollTest {

    private final WorkSourceRegistry registry = new WorkSourceRegistry();

    private static WorkSourceRegistry.Source sourceOf(WorkSourceType type) {
        return new WorkSourceRegistry.Source(UUID.randomUUID(), "TEST-source", type, "https://tracker.example.test",
                "TEST-project", "TEST-scope", UUID.randomUUID(), UUID.randomUUID(), true, true,
                new WorkSourceRegistry.Version(1, 1, 1), null, null, null, null, null, List.of());
    }

    @Test
    void aJiraSourceMayPollSoItsClientIsAsked() {
        assertTrue(registry.mayPollActivities(sourceOf(WorkSourceType.JIRA)));
    }

    @Test
    void aForgeIssueSourceNeverPollsSoNoClientIsBuilt() {
        assertFalse(registry.mayPollActivities(sourceOf(WorkSourceType.GITHUB)));
        assertFalse(registry.mayPollActivities(sourceOf(WorkSourceType.GITLAB)));
    }
}
