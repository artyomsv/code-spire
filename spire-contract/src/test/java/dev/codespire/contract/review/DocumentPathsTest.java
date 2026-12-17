package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentPathsTest {

    @ParameterizedTest
    @ValueSource(strings = {"README.md", "docs/a/b.MD", "x.adoc", "x.rst", "x.mdx", "notes.txt",
            "docs/claude.md.txt", "docs/requirements/goals.txt", "docs/v1.2/a.md", "docs/prompts.md"})
    void documents(String path) {
        assertTrue(DocumentPaths.isDocument(path));
    }

    /** Text that steers an agent or a build, and code whose folder only looks like a document. */
    @ParameterizedTest
    @ValueSource(strings = {"CLAUDE.md", "svc/CLAUDE.md", "AGENTS.md", "skills/x/SKILL.md", ".claude/rules/x.md",
            "svc/.claude/rules/x.md", ".agents/x.md", ".codespire", ".codespire.d/sql.md", ".codespire.md",
            "a/src/main/resources/prompts/p.md", "src/main/resources/p.txt", "requirements.txt",
            "svc/requirements-dev.txt", "GEMINI.md", ".github/copilot-instructions.md",
            ".github/instructions/java.instructions.md", ".cursor/rules/a.mdx", "tools/review-eval/prompts/agents/security.txt",
            "a/src/test/resources/prompt-baselines/b.txt", "public/robots.txt", "src/testdata/a.txt", "constraints.txt", "CMakeLists.txt", "src/A.java", "docs.md/A.java"})
    void notDocuments(String path) {
        assertFalse(DocumentPaths.isDocument(path));
    }

    @Test
    void noPathIsNoDocument() {
        assertFalse(DocumentPaths.isDocument(null));
    }
}
