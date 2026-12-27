package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.worksource.WorkSourceActivity;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A comment on the ticket that answers the land decision after a person took the pull request over. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkContinuedLandCommandIT extends WorkContinuedLandFixture {
    @Inject WorkTicketCommands commands;

    /** An allowed person writes this a minute after the decision opened, when the short form counts. */
    private void says(String id, String comment, String text) {
        Instant later = store.load(id).gate().openedAt().plusSeconds(60);
        clockAt(later);
        WorkSourceActivity activity = WorkSourceActivity.comment(comment, "900123", text).at(later).withoutRestriction();
        commands.accept(new WorkTicketCommands.Comment(store.load(id), sources.get(source).orElseThrow(), activity, null));
    }

    @Test
    void theApprovalMustNameTheDecision() throws Exception {
        String id = atLandGate();
        WorkGate gate = continueLand(id, HEAD).gate();

        says(id, "70201", "/approve");
        assertEquals(gate, store.load(id).gate());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND outcome='command_refused:land_command_must_name'", id));
        assertEquals(1, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='reply'", id));

        says(id, "70202", WorkGateCommand.line(gate, "approve"));
        assertEquals("APPROVED", store.load(id).gate().state());
        assertEquals("active", store.load(id).workflowStatus(), store.load(id).reason());
    }

    /** It merges nothing, so the short form is safe. */
    @Test
    void aShortRejectionStillStops() throws Exception {
        String id = atLandGate();
        continueLand(id, HEAD);
        says(id, "70203", "/reject");
        assertEquals("stopped", store.load(id).workflowStatus());
    }

    @Test
    void theShortFormStillApprovesALandNobodyTookOver() throws Exception {
        String id = atLandGate();
        says(id, "70204", "/approve");
        assertEquals("APPROVED", store.load(id).gate().state());
    }
}
