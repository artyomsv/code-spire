package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkControlTest {
    @Test void onlyTheTakeoverCarriesItsCause() throws Exception {
        var mapper = new ObjectMapper();
        var build = new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64));
        var original = new WorkControl("TEST-run", build, "TEST-branch", "11", "12", "13", "TEST-note", "TEST-head", "14");
        var older = mapper.valueToTree(original);
        ((com.fasterxml.jackson.databind.node.ObjectNode) older).remove("takeover");
        assertEquals(original, mapper.treeToValue(older, WorkControl.class));

        var cause = new WorkControl.Takeover("TEST-person", "submitted a review");
        var saved = original.withTakeover(cause);
        var loaded = mapper.readValue(mapper.writeValueAsBytes(saved), WorkControl.class);
        assertEquals(cause, loaded.takeover());
        var retry = loaded.action("15", "TEST-resume", "TEST-new").withBuildStart(1, "TEST-checkpoint");
        assertNull(retry.takeover());
        assertEquals(retry, mapper.readValue(mapper.writeValueAsBytes(retry), WorkControl.class));
        assertEquals(retry, retry.withTakeover(cause).withTakeover(null));
        assertNull(retry.action("16", "TEST-takeover", "TEST-later").resumeCheckpointRun());
        assertEquals(original, loaded.withTakeover(null));
        assertEquals(new WorkControl("TEST-run", build, "TEST-branch", "11", "12", "15", "TEST-resume", "TEST-new", "14"),
                loaded.action("15", "TEST-resume", "TEST-new"));
    }
}
