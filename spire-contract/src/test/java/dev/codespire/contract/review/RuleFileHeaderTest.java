package dev.codespire.contract.review;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The {@code .codespire.d/} file header (review quality increment 4a): selection by path, blocking, and never a failure. */
class RuleFileHeaderTest {

    @Test
    void aFileWithNoHeaderIsAlwaysLoadedAndNonBlocking() {
        RuleFileHeader header = RuleFileHeader.parse("# Java rules\n- Prefer explicit types.\n");
        assertSame(RuleFileHeader.NONE, header);
        assertTrue(header.matchesAny(List.of("docs/x.md")));
        assertFalse(header.blocking());
    }

    @Test
    void readsPathsAndBlockingWithComments() {
        RuleFileHeader header = RuleFileHeader.parse("""
                ---
                paths: ["**/*.java", 'build.gradle.kts']   # Java and the build
                blocking: true
                ---
                - Never log a token.
                """);
        assertNull(header.malformed());
        assertEquals(List.of("**/*.java", "build.gradle.kts"), header.paths());
        assertTrue(header.blocking());
    }

    @Test
    void aWindowsLineEndingHeaderReadsTheSame() {
        RuleFileHeader header = RuleFileHeader.parse("---\r\nblocking: false\r\npaths: [\"src/**\"]\r\n---\r\nrule\r\n");
        assertNull(header.malformed());
        assertEquals(List.of("src/**"), header.paths());
    }

    @Test
    void pathsSelectTheFileOnlyWhenAChangedPathMatches() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"**/*.java\"]\n---\n");
        assertTrue(header.matchesAny(List.of("README.md", "spire-llm/src/main/java/A.java")));
        assertFalse(header.matchesAny(List.of("README.md", "spire-ui/src/App.tsx")));
    }

    @Test
    void doubleStarSlashAlsoMatchesARootFile() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"**/*.java\"]\n---\n");
        assertTrue(header.matchesAny(List.of("Main.java")));
    }

    @Test
    void aSingleStarStaysInsideOneFolder() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"src/*.java\"]\n---\n");
        assertTrue(header.matchesAny(List.of("src/A.java")));
        assertFalse(header.matchesAny(List.of("src/deep/A.java")));
    }

    @Test
    void matchingIgnoresCaseAndALeadingDotSlash() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"./Docs/**\"]\n---\n");
        assertTrue(header.matchesAny(List.of("docs/guide/INDEX.md")));
    }

    @Test
    void aRegexCharacterInAGlobIsLiteral() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"a+b.md\"]\n---\n");
        assertTrue(header.matchesAny(List.of("a+b.md")));
        assertFalse(header.matchesAny(List.of("aab.md")));
    }

    @Test
    void aBraceGlobMakesTheHeaderMalformedNotAFailure() {
        RuleFileHeader header = RuleFileHeader.parse("---\npaths: [\"**/*.{ts,tsx}\"]\nblocking: true\n---\n");
        assertNotNull(header.malformed());
        assertTrue(header.malformed().contains("**/*.{ts,tsx}"), header.malformed());
        assertTrue(header.matchesAny(List.of("anything.txt")), "a malformed header loads the file always");
        assertFalse(header.blocking(), "a malformed header is never blocking");
    }

    @Test
    void anUnknownKeyIsMalformed() {
        RuleFileHeader header = RuleFileHeader.parse("---\nseverity: blocker\n---\n");
        assertTrue(header.malformed().contains("severity"), header.malformed());
        assertFalse(header.blocking());
    }

    @Test
    void anUnquotedPathsListIsMalformed() {
        assertNotNull(RuleFileHeader.parse("---\npaths: **/*.java\n---\n").malformed());
        assertNotNull(RuleFileHeader.parse("---\npaths: [**/*.java]\n---\n").malformed());
    }

    @Test
    void aBlockingValueOtherThanTrueOrFalseIsMalformed() {
        RuleFileHeader header = RuleFileHeader.parse("---\nblocking: yes\n---\n");
        assertNotNull(header.malformed());
        assertFalse(header.blocking());
    }

    @Test
    void anUnclosedHeaderIsMalformed() {
        RuleFileHeader header = RuleFileHeader.parse("---\nblocking: true\n- a rule\n");
        assertNotNull(header.malformed());
        assertFalse(header.blocking());
    }

    @Test
    void theMainFileHasNoHeaderEvenIfItStartsWithDashes() {
        RuleFile main = RuleFile.of(RuleFile.MAIN, "---\npaths: [\"x/**\"]\nblocking: true\n---\n");
        assertSame(RuleFileHeader.NONE, main.header());
    }

    @Test
    void declaredKindReadsOnlyAClosedHeader() {
        assertEquals("agent", RuleFileHeader.declaredKind("---\nkind: Agent   # an agent\n---\nx"));
        assertEquals("rule", RuleFileHeader.declaredKind("---\r\npaths: [\"a\"]\r\nkind: rule\r\n---\r\nx"));
        assertNull(RuleFileHeader.declaredKind("---\nkind: agent\nx"));
        assertNull(RuleFileHeader.declaredKind("no header"));
        assertNull(RuleFileHeader.declaredKind("---\npaths: [\"a\"]\n---\n"));
        assertNull(RuleFileHeader.declaredKind(null));
    }
}
