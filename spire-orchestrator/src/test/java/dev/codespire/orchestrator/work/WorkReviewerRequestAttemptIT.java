package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A person takes the item over while the forge is asked something: nobody is requested for an attempt that ended. */
@QuarkusTest
@TestSecurity(user = "TEST-review-admin", roles = "spire-admin")
class WorkReviewerRequestAttemptIT extends WorkReviewChecksFixture {

    @Test
    void aTakeoverDuringTheLastBranchReadGivesTheClaimBack() throws Exception {
        String id = delivered(61);
        takenOverAndContinued(id, HEAD);
        String requests = pulls() + "/requested_reviewers";
        forge.stubFor(post(urlEqualTo(requests)).willReturn(aResponse().withStatus(422)
                .withBody("{\"message\":\"Reviews may only be requested from collaborators.\"}")));
        observer.advance(id);
        forge.verify(1, postRequestedFor(urlEqualTo(requests)));
        execute("UPDATE work_activity_receipt SET created_at=now()-interval '11 minutes' WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id);

        List<String> reads = new ArrayList<>();
        QuarkusMock.installMockForType(new WorkPreparationSweep() {
            @Override
            public void sweep() {
                // The timer must not run on this stand-in.
            }

            @Override
            String head(WorkItemEvent item, String branch) {
                reads.add(branch);
                takeOver(id);
                return HEAD;
            }
        }, WorkPreparationSweep.class);
        observer.advance(id);
        assertEquals(1, reads.size());
        assertEquals("suspended", store.load(id).workflowStatus());
        forge.verify(1, postRequestedFor(urlEqualTo(requests)));
        assertEquals(0, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id));
    }

    /** A draft is marked ready at the forge first, and the attempt can end meanwhile. */
    @Test
    void anOrdinaryRequestIsNotWantedAfterATakeover() throws Exception {
        String id = delivered(61);
        List<Boolean> wanted = wantedAfterATakeover(id);
        observer.advance(id);
        assertEquals(List.of(true, false), wanted);
    }

    @Test
    void theRequestForARoundThatBeganIsNotWantedAfterATakeover() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        takenOverAndContinued(id, HEAD);
        reviewedAt(id, HEAD);
        approve(id);
        QuarkusMock.installMockForType(new InMemoryReviewLifecycle(state -> { }).using(events), ReviewLifecycleService.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                // No worker runs here.
            }
        }, CommandsEmitter.class);
        List<Boolean> wanted = wantedAfterATakeover(id);
        observer.advance(id);
        assertEquals(List.of(true, false), wanted);
    }

    /** Whether the request is wanted, asked before a takeover and again after it. */
    private List<Boolean> wantedAfterATakeover(String id) {
        List<Boolean> wanted = new ArrayList<>();
        QuarkusMock.installMockForType(new WorkReviewerRequests() {
            @Override
            boolean ensure(WorkItemEvent item, int minimumRound, BooleanSupplier stillWanted) {
                wanted.add(stillWanted.getAsBoolean());
                takeOver(id);
                wanted.add(stillWanted.getAsBoolean());
                return true;
            }

            @Override
            Optional<String> refusal(WorkItemEvent item) {
                return Optional.empty();
            }
        }, WorkReviewerRequests.class);
        return wanted;
    }

    private void takeOver(String id) {
        control.suspend(id, "scm", "TEST-late-takeover", "900123", HEAD);
    }
}
