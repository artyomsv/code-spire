package dev.codespire.contract.work;

import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.stream.Stream;

import static dev.codespire.contract.work.AgentInternet.Mode.HOSTS;
import static dev.codespire.contract.work.AgentInternet.Mode.OFF;
import static dev.codespire.contract.work.AgentInternet.Mode.OPEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A person approves what the agent may open, so a change of it is another binding; a preparation without it is as before. */
class WorkPreparationInternetTest {

    private static WorkPreparation preparation(int version) {
        WorkPreparation.Artifact artifact = new WorkPreparation.Artifact(new WorkIssueLocation(new WorkIssueRef(
                WorkSourceType.GITHUB, "https://tracker.example.test", "TEST-project", "71"), "71",
                URI.create("https://tracker.example.test/71")), "a".repeat(64));
        boolean checks = version >= WorkPreparation.VERIFY_BINDING;
        return new WorkPreparation(artifact, artifact, "main", "c".repeat(40), "codex", "TEST-model", "TEST-operator", version,
                null, null, checks ? List.of("TEST-check") : List.of(), checks ? 60 : 0);
    }

    private static WorkPreparation under(AgentInternet setting) {
        return preparation(WorkPreparation.VERIFY_BINDING).withAgentInternet(setting);
    }

    @Test
    void everySettingIsAnotherBinding() {
        List<WorkPreparation> all = List.of(under(null), under(new AgentInternet(OFF, List.of())),
                under(new AgentInternet(OPEN, List.of())), under(new AgentInternet(HOSTS, List.of("a.example.test"))),
                under(new AgentInternet(HOSTS, List.of("b.example.test"))),
                under(new AgentInternet(HOSTS, List.of("a.example.test", "b.example.test"))));
        assertEquals(all.size(), all.stream().map(WorkPreparation::binding).distinct().count());
    }

    /** The image decides what the build and its checks can run, so another one is another approval. */
    @Test
    void everyToolchainImageIsAnotherBinding() {
        AgentInternet listed = new AgentInternet(HOSTS, List.of("a.example.test"));
        List<WorkPreparation> all = List.of(under(null), under(null).withToolchain("test-java"),
                under(null).withToolchain("test-java2"), under(listed), under(listed).withToolchain("test-java"));

        assertEquals(all.size(), all.stream().map(WorkPreparation::binding).distinct().count());
        assertEquals("test-java", under(null).withToolchain("test-java").withAgentInternet(listed).toolchain());
        assertEquals(listed, under(listed).withToolchain("test-java").agentInternet());
        assertEquals(under(null), under(null).withToolchain(" "), "blank is the harness's own image");
        assertThrows(IllegalArgumentException.class,
                () -> preparation(WorkPreparation.PAY_WITH_BINDING).withToolchain("test-java"));
    }

    /** Spelled out from the format: a field added to the hash of a preparation with no setting would fail here. */
    @Test
    void withNoSettingTheBindingIsWhatAnOpenGateHolds() {
        StringBuilder value = new StringBuilder();
        Stream<String> artifact = Stream.of("GITHUB", "https://tracker.example.test", "TEST-project", "71", "a".repeat(64), "TRACKER", "");
        List<String> parts = artifact.toList();
        for (int i = 0; i < 2; i++) parts.forEach(part -> append(value, part));
        Stream.of("main", "c".repeat(40), "codex", "TEST-model", "", "API_KEY").forEach(part -> append(value, part));
        append(value.append("1#"), "TEST-check");
        append(value, "60");
        assertNull(under(null).agentInternet());
        assertEquals(WorkPreparation.digest(value.toString()), under(null).binding());
    }

    private static void append(StringBuilder value, String part) {
        value.append(part.length()).append(':').append(part);
    }

    @Test
    void aVersionBeforeTheChecksCarriesNone() {
        WorkPreparation old = preparation(WorkPreparation.PAY_WITH_BINDING);
        assertThrows(IllegalArgumentException.class, () -> old.withAgentInternet(new AgentInternet(OPEN, List.of())));
    }
}
