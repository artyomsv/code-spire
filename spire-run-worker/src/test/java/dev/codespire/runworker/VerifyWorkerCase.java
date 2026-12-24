package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.runtime.*;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.BeforeEach;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** One verify worker with fake storage and a fake runtime. */
abstract class VerifyWorkerCase {
    final RunCommand.ExecuteWorkRun held = HeldRunLauncherTest.COMMAND;
    final UUID attempt = UUID.randomUUID();
    final RunCommand.VerifyWork command = new RunCommand.VerifyWork(held.runId(), held.work(), attempt, HeldRunLauncherTest.HEAD, List.of("TEST-check"), 60);
    final Map<UUID, RunCommand.VerifyWork> running = new LinkedHashMap<>();
    final List<RunVerification.RunWorkVerified> finished = new ArrayList<>(), unsent = new ArrayList<>(), reported = new ArrayList<>();
    final Set<UUID> claimed = new HashSet<>();
    final List<UUID> removed = new ArrayList<>();
    /** The attempts whose removal is not owed any more. */
    final List<UUID> cleaned = new ArrayList<>();
    boolean removalFails;
    BooleanSupplier mayGoOn;
    /** What happens while the checks run. */
    Runnable duringChecks = () -> { };
    boolean heldPresent = true, unitPresent = true, revoked, cancelled, reportAccepted = true, verifyThrows;
    dev.codespire.runtime.RuntimeCallFailedException runtimeRefusal;
    /** Whether the row of the check still names this worker. */
    boolean isMine = true;
    /** The checks in hand that each pass left out of its list. */
    final List<Set<UUID>> askedWithout = new ArrayList<>();
    /** The checks that this worker's recovery took over. */
    final List<UUID> takenOver = new ArrayList<>();
    int verifies;
    /** Older checks of the same build, and whether they could be ended. The rule itself is proven by HeldBuildUsersTest. */
    List<UUID> others = List.of();
    boolean othersEnd = true;
    VerifyRun observation = new VerifyRun(HeldRunLauncherTest.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(0, 5, List.of("TEST-ok"))), false);

    final WorkVerifyStore store = new WorkVerifyStore() {
        // Every method the worker reaches is answered here; the parent would open a database.
        @Override HeldClaim claim(RunCommand.VerifyWork verify) {
            if (!claimed.add(verify.attemptId())) return HeldClaim.REDELIVERED;
            running.put(verify.attemptId(), verify);
            return HeldClaim.claimed(others);
        }
        @Override public boolean finish(RunVerification.RunWorkVerified result) {
            if (!isMine || running.remove(result.verification().attemptId()) == null) return false;
            finished.add(result); unsent.add(result);
            return true;
        }
        @Override public List<RunVerification.RunWorkVerified> unsent() { return List.copyOf(unsent); }
        @Override public void sent(UUID id) { unsent.removeIf(result -> result.verification().attemptId().equals(id)); }
        @Override boolean isOpen(UUID id) { return running.containsKey(id) || unsent.stream().anyMatch(result -> result.verification().attemptId().equals(id)); }
        @Override public List<RunCommand.VerifyWork> endable(RuntimeType arm, Set<UUID> inHand) { askedWithout.add(inHand); return List.copyOf(running.values()); }
        /** No check here is silent for so long. The rule itself is proven by LaneOffCheckTest. */
        @Override List<RunCommand.VerifyWork> leftByAll(RuntimeType arm, Set<UUID> inHand) { return List.of(); }
        @Override public boolean takeOver(UUID id) { takenOver.add(id); return true; }
        @Override public boolean isMine(UUID id) { return isMine; }
        @Override public void giveUp(UUID id) { throw new AssertionError("no test here stops a check that runs"); }
    };
    final WorkRunStore runs = new WorkRunStore() {
        @Override public Optional<Held> find(String id) {
            return heldPresent ? Optional.of(new Held(held, null, "TEST-unit", "ready", null, null, null, Instant.now())) : Optional.empty();
        }
        @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) { return revoked; }
    };
    class Runtime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        @Override public List<RunHandle> discoverUnits() { return unitPresent ? List.of(new RunHandle(held.runId(), "TEST-unit")) : List.of(); }
        @Override public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) { throw new AssertionError("verify creates no build"); }
        @Override public boolean publicationHeld(RunHandle run) { return true; }
        @Override public Finalization publishHeld(RunHandle run, PublicationKey key, UUID permit, RunUnitSpec spec,
                                                  java.util.function.Consumer<String> lines, BooleanSupplier allowed) { throw new AssertionError("verify publishes nothing"); }
        @Override public void destroyHeld(RunHandle run, PublicationKey key) { throw new AssertionError("verify keeps the held build"); }
        @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
            verifies++;
            mayGoOn = mayContinue;
            duringChecks.run();
            assertEquals(held.work().publicationKey(), key.value());
            if (runtimeRefusal != null) throw runtimeRefusal;
            if (verifyThrows) throw new IllegalStateException("TEST daemon refused");
            return observation;
        }
        @Override public void removeVerify(RunHandle run, UUID id) {
            removed.add(id);
            if (removalFails) throw new IllegalStateException("TEST daemon refused");
        }
    }
    final WorkVerifyWorker worker = new WorkVerifyWorker();

    @BeforeEach void wire() {
        worker.buildLane = BuildLaneTest.lane("on");
        worker.hand = new WorkInHand();
        worker.store = store;
        worker.runs = runs;
        worker.stored = new FakeStoredBuilds();
        worker.failures = new FakeRunFailures();
        worker.runtime = new Runtime();
        worker.users = new HeldBuildUsers() {
            @Override boolean end(String heldRunId, List<UUID> attempts, java.time.Duration limit) {
                assertEquals(held.runId(), heldRunId);
                assertEquals(others, attempts);
                return othersEnd;
            }
            @Override boolean hasBegunToRemove(UUID id) { return false; }
            @Override void cleaned(UUID id) {
                assertFalse(running.containsKey(id), "a check is cleaned only once its row says that it is over");
                cleaned.add(id);
            }
        };
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String runId, String slot) { return cancelled && slot.equals(RunDispatcher.CANCEL_SLOT); }
        };
        worker.registry = new RunRegistry();
        worker.successors = new HeldUnitSuccessors() {
            @Override public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun execution, RunCommand.VerifyWork verify) { return null; /* the fake runtime reads no topology */ }
        };
        worker.reporter = new RunVerificationReporter() {
            @Override public boolean report(RunVerification result) { if (reportAccepted) reported.add((RunVerification.RunWorkVerified) result); return reportAccepted; }
        };
    }

    void execute(RunCommand.VerifyWork verify) {
        worker.execute(Message.of((RunCommand) verify, () -> CompletableFuture.completedFuture(null)), verify).toCompletableFuture().join();
    }
    WorkVerification only() { assertEquals(1, finished.size()); return finished.getFirst().verification(); }
}
