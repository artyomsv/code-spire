package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Checks that ran again and pass start the review, or the item goes to a person (artyomsv/code-spire#788). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunGreenIT extends WorkCheckRerunFixture {
    /** The checks ran again and pass; the setting's window for a skipped review is over, so only the factory looks. */
    private String passedAfterTheWindow() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        theForgeHadTimeToAnswer(id);
        execute("UPDATE review_checks_wait SET waiting_since=now()-interval '9 days' WHERE review_id=?", review);
        checkRuns(HEAD, """
                {"id":12,"name":"TEST-types","status":"completed","conclusion":"success","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        return id;
    }

    private void reviewerAccount(Optional<String> credential) {
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override public Optional<String> packForReview(String reviewId) { return credential; }
        }, WorkerCredentials.class);
    }

    /** The heads whose review was started. */
    private List<String> startedReviews() {
        List<String> heads = new ArrayList<>();
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) { heads.add(((ActionCommand.FetchDiff) command).commit()); }
        }, CommandsEmitter.class);
        return heads;
    }

    @Test void greenChecksStartTheReviewAfterItsWindowToo() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        observer.advance(id);
        assertEquals(List.of(HEAD), commands);
        assertEquals("active", store.load(id).workflowStatus());
        observer.advance(id);
        assertEquals(1, commands.size());
        assertEquals("active", store.load(id).workflowStatus());
        sent(1);
        noBuild(id);
    }

    private void noBuild(String id) {
        dispatcher.drain();
        assertTrue(queueKinds().isEmpty());
        assertEquals(1, heldCommands.size(), "only the original build");
        assertEquals(0, store.load(id).progress().repairs());
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void aRefusedFactoryReadDoesNotOverrideAGreenReviewGate() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/runs/1")).willReturn(aResponse().withStatus(403)));
        freshObserver().advance(id);
        assertEquals(List.of(HEAD), commands);
        noBuild(id);
        sent(1);
    }

    @Test void aGreenGateWaitsForTheClaimedWorkflowEvenAfterRestart() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        String run = "/repos/" + scope + "/actions/runs/1";
        forge.stubFor(get(urlEqualTo(run)).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"in_progress"}""")));
        freshObserver().advance(id);
        runsAgain(id);
        forge.stubFor(get(urlEqualTo(run)).willReturn(aResponse().withStatus(502)));
        freshObserver().advance(id);
        runsAgain(id);
        assertTrue(commands.isEmpty());
        forge.stubFor(get(urlEqualTo(run)).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"success"}""")));
        freshObserver().advance(id);
        assertEquals(List.of(HEAD), commands);
        noBuild(id);
        sent(1);
    }

    @Test void aWorkerThatReadGreenBeforeAnotherRevivedDoesNothing() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        WorkReview late = freshObserver();
        late.checkRepairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        ChecksReader reader = late.checkRepairs.gate;
        late.checkRepairs.gate = new ChecksReader() {
            private boolean first = true;
            @Override public ChecksVerdict read(ChecksWait wait) {
                ChecksVerdict seen = reader.read(wait);
                if (first) {
                    first = false;
                    observer.advance(id);
                    assertEquals(List.of(HEAD), commands);
                }
                return seen;
            }
        };
        late.advance(id);
        assertEquals(List.of(HEAD), commands);
        assertEquals("active", store.load(id).workflowStatus());
        noBuild(id);
        sent(1);
    }

    @Test void aGreenReadSupersededByRunningChecksCannotReviveOrHandOver() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        WorkReview late = freshObserver();
        late.checkRepairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        ChecksReader reader = late.checkRepairs.gate;
        late.checkRepairs.gate = new ChecksReader() {
            @Override public ChecksVerdict read(ChecksWait wait) {
                ChecksVerdict seen = reader.read(wait);
                checkRuns(HEAD, """
                        {"id":13,"name":"TEST-types","status":"in_progress","app":{"slug":"github-actions"}}""");
                return seen;
            }
        };
        late.advance(id);
        runsAgain(id);
        assertTrue(commands.isEmpty());
        noBuild(id);
    }

    @Test void greenChecksWithoutAReviewerAccountGoToAPerson() throws Exception {
        String id = passedAfterTheWindow();
        reviewerAccount(Optional.empty());
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_not_restarted", HEAD);

        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        assertEquals(List.of(HEAD), commands, "a Recheck after the repair starts it, in a new attempt on the same head");
        assertEquals("active", store.load(id).workflowStatus());
    }

    @Test void aSettingSwitchedOffDuringTheReadStartsNoReview() throws Exception {
        String id = passedAfterTheWindow();
        List<String> commands = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        WorkReviewCheckRepairs repairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        ChecksReader gate = repairs.gate;
        repairs.gate = new ChecksReader() {
            @Override public ChecksVerdict read(ChecksWait wait) {
                ChecksVerdict verdict = gate.read(wait);
                skippedReviewsStay();
                return verdict;
            }
        };
        WorkReview late = freshObserver();
        late.checkRepairs = repairs;
        late.advance(id);
        assertEquals(List.of(), commands);
        runsAgain(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_not_restarted", HEAD);
    }

    /** The base branch may have moved into a conflict meanwhile: there is still no review and no repair to wait for. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void greenChecksThatStartNoReviewGoToAPerson(boolean conflicting) throws Exception {
        String id = passedAfterTheWindow();
        if (conflicting) dirty(HEAD);
        skippedReviewsStay();
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_not_restarted", HEAD);
        assertTrue(WorkReviewRecheckHistory.candidate(store.load(id)));
        assertTrue(fixResource.get(id).rounds().isEmpty());
        sent(1);
    }
}
