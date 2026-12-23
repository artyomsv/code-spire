package dev.codespire.workspace;

import dev.codespire.workspace.PushRefusedException.Category;
import java.util.List;
import org.eclipse.jgit.transport.RemoteRefUpdate.Status;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PushResponseTest {
    private static final Status OTHER = Status.REJECTED_OTHER_REASON;
    private static final String INTERNAL = "Internal Error: commit_refs_rules TEST-secret";

    @Test
    void internalErrorNeedsBothSignalsAndTheGenericStatus() {
        assertEquals(Category.INTERNAL, PushResponse.classify(OTHER, "internal error", "commit_refs_rules"));
        String incident = "fatal error in commit_refs_rules";
        assertEquals(Category.INTERNAL, PushResponse.classify(OTHER, incident, null));
        assertEquals(Category.ACCESS, PushResponse.classify(OTHER, incident, "permission denied"));
        assertEquals(Category.UNKNOWN, PushResponse.classify(OTHER, "fatal error elsewhere: commit_refs_rules", null));
        assertEquals(Category.UNKNOWN, PushResponse.classify(OTHER, "internal error", null));
        assertEquals(Category.UNKNOWN, PushResponse.classify(OTHER, "", ""));
        assertNotEquals(Category.INTERNAL, PushResponse.classify(OTHER, "internal error", "commit_refs_rules_extra"));
        assertNotEquals(Category.INTERNAL, PushResponse.classify(OTHER, "internal errors", "commit_refs_rules"));
        assertEquals(Category.UNKNOWN, PushResponse.classify(Status.NOT_ATTEMPTED, INTERNAL, null));
        assertEquals(Category.UNKNOWN, assertThrows(PushRefusedException.class,
                () -> PushResponse.check(List.of())).category());
    }

    @Test
    void explicitRefusalsWinAcrossBothChannels() {
        assertEquals(Category.POLICY, PushResponse.classify(OTHER, INTERNAL, "branch rule violation"));
        assertEquals(Category.ACCESS, PushResponse.classify(OTHER, "permission denied", INTERNAL));
        assertEquals(Category.MOVED, PushResponse.classify(OTHER, "non-fast-forward", INTERNAL));
        assertEquals(Category.MOVED, PushResponse.classify(Status.REJECTED_REMOTE_CHANGED, INTERNAL, null));
        PushRefusedException failure = PushRefusedException.refused(List.of(INTERNAL));
        assertFalse((failure + failure.refusals().toString()).contains("TEST-secret"));
    }
}
