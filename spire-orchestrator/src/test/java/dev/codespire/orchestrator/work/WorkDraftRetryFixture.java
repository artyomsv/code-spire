package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult.RunFailed;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;


abstract class WorkDraftRetryFixture extends WorkPlanRunFixture {
    @Inject WorkDraftRetries retries;
    @Inject WorkDraftResults results;
    @Inject WorkDraftTransitions draftsUnderLock;
    @Inject FactoryRunProjection runs;
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject dev.codespire.orchestrator.factory.RunCharges charges;

    volatile Instant time = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @BeforeEach
    void controlledClock() {
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return time; }
        }, WorkClock.class);
    }

    static RunFailed failure(String runId) {
        return new RunFailed(runId, "IMAGE_UNAVAILABLE", "TEST", false, Map.of("INPUT", 10L), List.of());
    }

    void advance(long seconds) {
        time = time.plusSeconds(seconds);
        draftSweep.sweep();
    }

    WorkDraftHistory.Phase shown(String id, String phase) {
        return resource.get(id).draftRetries().stream().filter(row -> phase.equals(row.phase())).findFirst().orElseThrow();
    }

    String running(String phase) throws Exception {
        return "spec".equals(phase) ? started("spec-approve", 151) : planRunning("plan-approve", 152);
    }
}
