package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The steps of a plan whose finished builds are in a build store that may be silent. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkStepRetryStoreIT extends WorkStepsFixture {

    private static final String FIRST_HEAD = "1".repeat(40);

    private final Set<UUID> silent = new HashSet<>();
    private final List<String> asked = new ArrayList<>();
    private UUID buildStore;

    @BeforeEach
    void aStoreOfThisTest() throws Exception {
        WorkBuildStoreCase.silentStores(silent, asked);
        buildStore = new SelectedStores(dataSource).select("a");
    }

    @AfterEach
    void forgetTheStore() throws Exception {
        new SelectedStores(dataSource).clear();
    }

    /** The build of the step that was sent last is in the store, and its verify is sent. */
    private RunCommand.ExecuteWorkRun storedStep() {
        RunCommand.ExecuteWorkRun build = last();
        saga.on(ready(build, FIRST_HEAD, "TEST-decision-1").withHeldIn(HeldIn.store(buildStore)));
        verifier.drain();
        return build;
    }

    private void refusesWhileSilentAndThenRetriesFrom(String id, RunCommand.ExecuteWorkRun start) {
        silent.add(buildStore);
        WorkItemTransitions.Outcome refused = retry(id);
        assertEquals("503 build_store_silent", refused.status() + " " + refused.reason());
        assertEquals("OPEN", store.load(id).gate().state());

        silent.clear();
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        assertEquals(start.runId(), last().execution().startFromRunId());
    }

    @Test
    void aRetryOfTheFirstStepWaitsForItsOwnBuild() throws Exception {
        String id = building("autonomous", 241, 2);
        RunCommand.ExecuteWorkRun first = storedStep();
        verifyResults.apply(failed(verifies.getLast()));

        refusesWhileSilentAndThenRetriesFrom(id, first);
    }

    /** The second step's run failed, so its retry starts from the build of the first step again. */
    @Test
    void aRetryOfALaterStepWaitsForTheBuildBeforeIt() throws Exception {
        String id = building("autonomous", 242, 2);
        RunCommand.ExecuteWorkRun first = storedStep();
        verifyResults.apply(passed(verifies.getLast()));
        dispatcher.drain();
        saga.on(runFailed(last(), "RUNTIME_UNAVAILABLE"));
        assertState(store.load(id), "verify", "waiting_approval", "verify_unverified");

        refusesWhileSilentAndThenRetriesFrom(id, first);
    }

    @Test
    void theNextStepIsNotSentWhileTheStoreOfTheBuildBeforeItIsSilent() throws Exception {
        String id = building("autonomous", 243, 2);
        RunCommand.ExecuteWorkRun first = storedStep();
        verifyResults.apply(passed(verifies.getLast()));
        silent.add(buildStore);

        dispatcher.drain();

        assertEquals(first.runId(), last().runId(), "no other build was sent");
        assertState(store.load(id), "build", "active", "phase_started");

        silent.clear();
        dispatcher.drain();
        assertEquals(first.runId(), last().execution().startFromRunId());
    }

    /** The step starts where its refused build should have: from the step before, here from the base. */
    @Test
    void aRetryAfterARefusedPushNeedsNoStoreOfTheStepsOwnBuild() throws Exception {
        String id = building("autonomous", 244, 2);
        storedStep();
        verifyResults.apply(failed(verifies.getLast()));
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        saga.on(refused());
        silent.add(buildStore);
        asked.clear();

        retryRefusal(store.load(id).gate(), 200, "phase_started");
        dispatcher.drain();

        assertNull(last().execution().startFromRunId());
        assertEquals(List.of(), asked);
    }
}
