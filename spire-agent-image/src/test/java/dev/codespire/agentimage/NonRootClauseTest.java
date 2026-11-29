package dev.codespire.agentimage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The non-root clause on its own: root fails however it is spelled, a named user fails, a numeric uid passes. */
class NonRootClauseTest {

    /** A user named rather than numbered fails: Kubernetes runAsNonRoot cannot check a name. */
    @Test
    void aNamedUserFails() {
        for (String user : List.of("agent", "agent:agent", "agent:1001")) {
            ConformanceReport.Verification verification = NonRootClause.of(user);

            assertFalse(verification.passed(), user);
            assertTrue(verification.detail().contains("must be numeric"), user);
        }
    }

    @Test
    void rootFailsInEverySpelling() {
        for (String user : List.of("root", "0", "root:root", "0:0", "")) {
            assertFalse(NonRootClause.of(user).passed(), user);
        }
        assertFalse(NonRootClause.of(null).passed(), "no USER is root");
    }

    @Test
    void aNumericNonRootUidPasses() {
        for (String user : List.of("1001", "1001:1001", "1001:agent")) {
            assertTrue(NonRootClause.of(user).passed(), user);
        }
    }
}
