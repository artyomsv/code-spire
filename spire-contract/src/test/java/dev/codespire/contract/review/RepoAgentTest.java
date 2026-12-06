package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A repository agent file in {@code .codespire.d/} (review agents, increment 1, spec §1). */
class RepoAgentTest {

    private static final String FILE = ".codespire.d/migrations.md";

    @Test
    void parsesAFullHeader() {
        RepoAgent agent = RepoAgent.parse(FILE, """
                ---
                kind: agent
                name: migrations            # unique per repository
                paths: ["**/db/migration/**"]
                run: separate
                model: strong
                blocking: true
                ---
                You review database migrations. Check locks taken on large tables.
                """);
        assertNull(agent.malformed());
        assertEquals(FILE, agent.file());
        assertEquals("migrations", agent.name());
        assertEquals(List.of("**/db/migration/**"), agent.paths());
        assertEquals("separate", agent.run());
        assertEquals("strong", agent.model());
        assertTrue(agent.blocking());
        assertTrue(agent.body().startsWith("You review"));
        assertTrue(agent.matchesAny(List.of("app/db/migration/V1__a.sql")));
        assertFalse(agent.matchesAny(List.of("app/src/A.java")));
    }

    @Test
    void defaults() {
        RepoAgent agent = RepoAgent.parse(FILE, "---\nkind: agent\nname: db\n---\nCheck the TEST queries.\n");
        assertNull(agent.malformed());
        assertEquals("strong", agent.model());
        assertFalse(agent.blocking());
        assertTrue(agent.paths().isEmpty());
        assertTrue(agent.matchesAny(List.of("anything")));
    }

    /** No {@code run:} is not "combined": the repository's depth decides (increment 2, Decision 2). */
    @Test
    void anAbsentRunIsNull() {
        RepoAgent agent = RepoAgent.parse(FILE, "---\nkind: agent\nname: db\n---\nCheck the TEST queries.\n");

        assertNull(agent.run());
        assertEquals("separate", agent.runOr("separate"));
        assertEquals("combined", agent.runOr("combined"));
    }

    @Test
    void anExplicitRunWins() {
        RepoAgent agent = RepoAgent.parse(FILE,
                "---\nkind: agent\nname: db\nrun: combined\n---\nCheck the TEST queries.\n");

        assertEquals("combined", agent.run());
        assertEquals("combined", agent.runOr("separate"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "kind: agent\n",
        "kind: agent\nname: Mig\n",
        "kind: agent\nname: abcdefghijabcdefghijabcdefghijabc\n",
        "kind: agent\nname: security\n",
        "kind: agent\nname: db\nrun: both\n",
        "kind: agent\nname: db\nmodel: huge\n",
        "kind: agent\nname: db\nblocking: yes\n",
        "kind: agent\nname: db\npaths: \"a\"\n",
        "kind: agent\nname: db\nowner: x\n",
        "kind: agent\nname: db\nname\n"
    })
    void refusesABadHeader(String keys) {
        RepoAgent agent = RepoAgent.parse(FILE, "---\n" + keys + "---\nCheck the TEST queries.\n");
        assertNotNull(agent.malformed(), keys);
    }

    @Test
    void refusesABlankBody() {
        assertNotNull(RepoAgent.parse(FILE, "---\nkind: agent\nname: db\n---\n  \n").malformed());
    }

    @Test
    void refusesALongBody() {
        String header = "---\nkind: agent\nname: db\n---\n";
        assertNull(RepoAgent.parse(FILE, header + "x".repeat(RepoAgent.MAX_BODY_CHARS)).malformed());
        assertNotNull(RepoAgent.parse(FILE, header + "x".repeat(RepoAgent.MAX_BODY_CHARS + 1)).malformed());
    }

    @Test
    void aThirtyTwoCharacterNameIsAllowed() {
        assertNull(RepoAgent.parse(FILE, "---\nkind: agent\nname: " + "a".repeat(32) + "\n---\nx\n").malformed());
    }

    @Test
    void anUnknownKindIsNeverARule() {
        RuleFile file = RuleFile.of(".codespire.d/x.md", "---\nkind: rule\n---\nr");
        assertFalse(file.agent());
        assertEquals("rule", RuleFileHeader.declaredKind(file.text()));
    }

    @Test
    void anAgentFileIsAnAgent() {
        assertTrue(RuleFile.of(".codespire.d/x.md", "---\nkind: agent\nname: x\n---\nr").agent());
        assertFalse(RuleFile.of(RuleFile.MAIN, "---\nkind: agent\nname: x\n---\nr").agent());
        assertFalse(RuleFile.notDelivered(".codespire.d/x.md", "TEST note").agent());
    }

    @Test
    void anUnclosedHeaderStaysAMalformedRule() {
        RuleFile file = RuleFile.of(".codespire.d/x.md", "---\nkind: agent\nname: a\nbody");
        assertFalse(file.agent());
        assertEquals("the header has no closing ---", file.header().malformed());
    }
}
