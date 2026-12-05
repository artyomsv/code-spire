package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The rule file a finding cites (review quality increment 4b): carried by every wither and on the wire. */
class FindingRuleTest {

    private static final Finding ORIGINAL = new Finding("src/A.java", new LineRange(3, 7), Severity.BLOCKER,
            FindingCategory.RULES, "TEST message", "TEST suggestion", ".codespire.d/java.md");

    @Test
    void everyWitherKeepsTheRule() {
        assertEquals(".codespire.d/java.md", ORIGINAL.withCategory(FindingCategory.STYLE).rule());
        assertEquals(".codespire.d/java.md", ORIGINAL.withSeverity(Severity.MINOR).rule());
    }

    @Test
    void everyWitherKeepsTheAgent() {
        Finding tagged = ORIGINAL.withAgent("migrations");
        assertEquals("migrations", tagged.agent());
        assertEquals("migrations", tagged.withCategory(FindingCategory.STYLE).agent());
        assertEquals("migrations", tagged.withSeverity(Severity.MINOR).agent());
        assertEquals("migrations", tagged.withRule(null).agent());
        assertEquals("migrations", tagged.withScenario("TEST scenario").agent());
        assertNull(ORIGINAL.agent());
    }

    @Test
    void theSeverityWitherKeepsEveryOtherComponent() {
        Finding lowered = ORIGINAL.withSeverity(Severity.MINOR);
        assertEquals(new Finding("src/A.java", new LineRange(3, 7), Severity.MINOR, FindingCategory.RULES,
                "TEST message", "TEST suggestion", ".codespire.d/java.md"), lowered);
    }

    @Test
    void theRuleWitherChangesOnlyTheRule() {
        assertEquals(new Finding("src/A.java", new LineRange(3, 7), Severity.BLOCKER, FindingCategory.RULES,
                "TEST message", "TEST suggestion", null), ORIGINAL.withRule(null));
    }

    @Test
    void theShorterConstructorsCiteNoRule() {
        assertNull(new Finding("src/A.java", new LineRange(3, 3), Severity.MINOR, FindingCategory.RULES, "m", null)
                .rule());
        assertNull(new Finding("src/A.java", new LineRange(3, 3), Severity.MINOR, "m", null).rule());
    }

    @Test
    void theRuleRoundTripsAndAnOldFindingDecodesWithNone() throws Exception {
        ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        assertEquals(ORIGINAL, mapper.readValue(mapper.writeValueAsString(ORIGINAL), Finding.class));

        Finding old = mapper.readValue("""
                {"path":"src/A.java","range":{"startLine":3,"endLine":3},"severity":"MINOR","category":"RULES",
                 "message":"m","suggestion":null}""", Finding.class);
        assertNull(old.rule());
    }
}
