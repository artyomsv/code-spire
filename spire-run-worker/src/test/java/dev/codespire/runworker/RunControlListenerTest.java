package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import dev.codespire.contract.event.RunEventRecord;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A cancel that actually cancels.
 *
 * <p>The command branch used to log the request and return: {@code RunRuntime.cancel} existed and
 * worked, and nothing called it from dispatch. An operator cancelling a run got no error and no
 * effect, and the run kept spending until its wall clock — the same failure shape as the silent turn
 * cap this project has already learned from, where a no-op is indistinguishable from a lost message.
 *
 * <p>The obstacle beyond wiring is the channel. {@code run-commands-in} is ordered and blocking, and
 * the launcher holds it for the run's whole duration, so a cancel delivered there would be read only
 * once the run it cancels had already finished. Control has its own topic and its own listener.
 */
class RunControlListenerTest {
    @Test void heldWorkControlReachesDurableRevocationInsteadOfM1Cancel() {
        var hold=new RunCommand.HoldWorkRun("TEST-held-run",new dev.codespire.contract.work.WorkRunBinding(
                "TEST-item",1,java.util.UUID.randomUUID(),"a".repeat(64)));
        var received=new ArrayList<RunCommand.HoldWorkRun>();
        var listener=new RunControlListener();listener.workRuns=new WorkRunWorker(){
            @Override public void hold(RunCommand.HoldWorkRun command){received.add(command);}
        };
        listener.onControl(hold);assertEquals(List.of(hold),received);
    }

    private static final String RUN_ID = "run::github:TEST-acme/app:s:1";

    /** Named once, so the registration and the harness fake cannot disagree about it. */
    private static final String HARNESS = "codex";

    private static final RunCommand.CancelRun CANCEL =
            new RunCommand.CancelRun(RUN_ID, "the operator asked");

    /** Records what was cancelled, and can refuse to. */
    private static final class FakeRuntime implements RunRuntime {
        final List<RunHandle> cancelled = new ArrayList<>();
        RuntimeException cancelFails;

        @Override
        public RuntimeType type() {
            return null;
        }

        @Override
        public RuntimeCapabilities capabilities() {
            return null;
        }

        @Override
        public RunHandle create(RunUnitSpec spec) {
            throw new UnsupportedOperationException("the control listener never creates anything");
        }

        @Override
        public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
        }

        @Override
        public void cancel(RunHandle handle) {
            cancelled.add(handle);
            if (cancelFails != null) {
                throw cancelFails;
            }
        }

        final List<String> steered = new ArrayList<>();

        RuntimeException steerFails;

        @Override
        public void steer(RunHandle handle, String instruction) {
            steered.add(instruction);
            if (steerFails != null) {
                throw steerFails;
            }
        }

        @Override
        public Finalization salvage(RunHandle handle) {
            throw new UnsupportedOperationException("cancel is not salvage: the launcher does that");
        }

        @Override
        public void destroy(RunHandle handle) {
            throw new UnsupportedOperationException("cancel is not delete");
        }

        @Override
        public List<RunHandle> discoverUnits() {
            return List.copyOf(units);
        }

        /** Units that exist but are not registered here: a create still running, or another replica's. */
        final List<RunHandle> units = new ArrayList<>();

        @Override
        public Duration drainWindow() {
            return Duration.ofSeconds(1);
        }
    }

    private final FakeRuntime runtime = new FakeRuntime();
    private final RunRegistry registry = new RunRegistry();

    /** Declares whatever the test needs, so a capability is a value rather than a fixture. */
    private static final class FakeHarness implements dev.codespire.harness.HarnessAdapter {
        boolean steers;

        @Override
        public dev.codespire.harness.HarnessType type() {
            return dev.codespire.harness.HarnessType.CODEX;
        }

        @Override
        public dev.codespire.harness.HarnessCapabilities capabilities() {
            return new dev.codespire.harness.HarnessCapabilities(true, true, steers, false, true);
        }

        @Override
        public dev.codespire.harness.PromptDelivery promptDelivery() {
            return dev.codespire.harness.PromptDelivery.STDIN;
        }

        @Override
        public List<String> command(dev.codespire.harness.HarnessInvocation invocation) {
            return List.of();
        }

        @Override
        public java.util.Map<String, String> environment(dev.codespire.harness.HarnessInvocation invocation) {
            return java.util.Map.of();
        }

        @Override
        public java.util.Optional<dev.codespire.harness.RunEvent> parse(String line) {
            return java.util.Optional.empty();
        }

        @Override
        public dev.codespire.harness.TerminalOutcome classify(int exitCode,
                                                              dev.codespire.harness.RunEventSummary seen) {
            return dev.codespire.harness.TerminalOutcome.success("ok");
        }

        @Override
        public dev.codespire.harness.UsageReport usage(dev.codespire.harness.RunEventSummary seen) {
            return dev.codespire.harness.UsageReport.unknown();
        }
    }

    /**
     * Collects the transcript lines an operator would see.
     *
     * <p>A {@link RunNotes} rather than a transcript subclass: the worker no longer numbers its
     * own lines. The run's own event stream is the single sequence authority, and the listener
     * reaches it through the registry, so this stands in for that one instance.
     */
    private final class NoteCollector implements RunNotes {

        @Override
        public void note(String kind, String text, boolean error) {
            notes.add(new RunEventRecord(RUN_ID, notes.size() + 1L, java.time.Instant.now(),
                    kind, text, error));
        }
    }

    private final FakeHarness harness = new FakeHarness();

    private final NoteCollector noteCollector = new NoteCollector();

    /** Collects the transcript lines an operator would see. */
    private final List<RunEventRecord> notes = new ArrayList<>();

    /**
     * Records what the listener writes durably, and throws from everything else.
     *
     * <p>The inherited methods open a real {@code DataSource}. A fake that answered them with a
     * plausible no-op is how this milestone shipped a feature that was green and inert seven times
     * over — once silently, under a catch — so anything the listener is not expected to call fails
     * loudly instead.
     */
    private static final class FakeClaims extends RunClaimStore {
        final List<String> claimed = new ArrayList<>();
        RuntimeException failWith;

        @Override
        public boolean claim(String runId, String slot) {
            if (failWith != null) {
                throw failWith;
            }
            return claimed.add(runId + "/" + slot);
        }

        @Override
        public boolean taken(String runId, String slot) {
            throw new UnsupportedOperationException(
                    "the listener records a cancel; reading one is the dispatcher's job");
        }

        @Override
        public void release(String runId, String slot) {
            throw new UnsupportedOperationException("the listener releases nothing");
        }
    }

    private final FakeClaims claims = new FakeClaims();

    private RunControlListener listener() {
        RunControlListener listener = new RunControlListener();
        listener.runtime = runtime;
        listener.registry = registry;
        listener.claims = claims;
        listener.harnesses = new HarnessRegistry() {
            @Override
            public dev.codespire.harness.HarnessAdapter forName(String name) {
                // HONOURS ITS ARGUMENT. The fake this replaces returned the harness for any name
                // at all, null included, which made the real registry's null-rejection
                // unreachable from this suite -- so the two-read race that produced that null
                // passed all sixteen cases here while escaping the channel in production.
                if (!HARNESS.equals(name)) {
                    throw new IllegalArgumentException("a run must name its harness: " + name);
                }
                return harness;
            }
        };
        return listener;
    }

    @Test
    void aCancelStopsTheRunningSandbox() {
        // The whole defect: the branch logged and returned, so cancel had no error and no effect.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(CANCEL);

        assertEquals(1, runtime.cancelled.size());
        assertEquals("container-abc123", runtime.cancelled.getFirst().providerRunId());
    }

    @Test
    void aCancelNeitherSalvagesNorDestroys() {
        // Cancel is not delete. The launcher is still blocked on the agent's exit, so stopping the
        // containers makes that call return and the ordinary terminal path runs — which already
        // salvages before it destroys. Doing either here would race the launcher for the same
        // streams, or throw away checkpoints the run had already pushed.
        //
        // Asserted by the fake throwing on both: if the listener ever reaches them, this fails.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(CANCEL);

        assertEquals(1, runtime.cancelled.size());
    }

    @Test
    void aCancelForAnUnknownRunIsHarmless() {
        // Late, duplicate, or another replica's. A listener that failed on any of those would stop
        // delivering the cancels that still matter.
        listener().onControl(CANCEL);

        assertTrue(runtime.cancelled.isEmpty());
    }

    @Test
    void aCancelDuringCreateReachesTheUnitOfAnArmThatHoldsNoPublication() {
        // The Kubernetes arm's create waits minutes for two pods and is not in the registry yet. Its
        // create stops only when the unit's own cancel mark is set, which runtime.cancel does.
        runtime.units.add(new RunHandle("run::github:TEST-acme/app:s:2", "test-other-anchor"));
        runtime.units.add(new RunHandle(RUN_ID, "test-anchor"));

        listener().onControl(CANCEL);

        assertEquals(List.of(new RunHandle(RUN_ID, "test-anchor")), runtime.cancelled);
    }

    @Test
    void aCancelIsRecordedSoTheRunIsReportedCancelledNotBroken() {
        // Stopping the containers and saying WHY the run ended are two different facts. Without the
        // record the launcher classifies the killed agent as an ordinary non-zero exit, and an
        // operator who cancelled a run is told it failed.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(CANCEL);

        assertTrue(registry.wasCancelled(RUN_ID));
    }

    @Test
    void aSecondCancelIsAcceptedAndChangesNothing() {
        // Two cancels record one cancellation. The second is a duplicate delivery or an impatient
        // operator; neither should fail the channel.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);
        RunControlListener listener = listener();

        listener.onControl(CANCEL);
        listener.onControl(CANCEL);

        assertTrue(registry.wasCancelled(RUN_ID));
        assertEquals(2, runtime.cancelled.size(),
                "stopping an already-stopped sandbox is harmless; refusing to would leave a run "
                        + "alive when the first stop had failed");
    }

    @Test
    void aRuntimeThatRefusesToStopDoesNotFailTheChannel() {
        // Nacking would redeliver the record and try to cancel a run that may by then have ended
        // normally — and the cancellation is already recorded, so the result says so either way.
        runtime.cancelFails = new IllegalStateException("the daemon refused");
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(CANCEL);

        assertTrue(registry.wasCancelled(RUN_ID));
    }

    /**
     * A cancel for a run no replica is executing is RECORDED, not merely logged.
     *
     * <p>This is the half that used to be lost. The registry is populated only once {@code create}
     * returns, and create blocks on the init clone for up to fifteen minutes — so a run queued on
     * the topic, cloning, or dispatch-uncertain with its record unconsumed reached this branch,
     * which wrote a debug line and returned. Nothing durable, and the endpoint had already answered
     * 202. The dispatcher reads this claim before it creates anything.
     *
     * <p>The other three cases that reach this branch — late, duplicate, another replica's — write
     * the same row, and it is harmless for all three: nothing reads it once the run is over, and
     * every replica racing to write it is an ON CONFLICT DO NOTHING away from being a no-op.
     */
    @Test
    void aCancelForARunThatHasNotStartedIsRecordedDurably() {
        // Nothing registered: this replica is not executing it, and cannot tell whether ANY is.
        listener().onControl(CANCEL);

        assertEquals(List.of(RUN_ID + "/" + RunDispatcher.CANCEL_SLOT), claims.claimed,
                "a cancel that reaches no live run must survive in the claim table, or the run "
                        + "starts anyway and spends its whole wall clock");
        assertTrue(runtime.cancelled.isEmpty(), "there is no sandbox to stop yet");
    }

    /**
     * A database fault while recording a cancel is reported, never thrown.
     *
     * <p>This channel's failure strategy is {@code ignore}, so an exception escaping here drops the
     * record with no trace at all — the silence this listener exists to remove. The cancel is not
     * durable in that case, which is worth a WARN and is not worth also losing every later control
     * command for the same run.
     */
    @Test
    void aClaimStoreFaultDoesNotEscapeTheControlChannel() {
        claims.failWith = new IllegalStateException("could not read the claim table");

        assertDoesNotThrow(() -> listener().onControl(CANCEL));
    }

    @Test
    void aPoisonRecordIsSkipped() {
        // The never-throw deserializer yields null for a record it cannot read.
        listener().onControl(null);

        assertTrue(runtime.cancelled.isEmpty());
    }

    @Test
    void anExecuteOnTheControlTopicIsRefusedLoudlyRatherThanRun() {
        // Silently ignoring it would be a run that never happens and nobody is told about; running
        // it here would put an hour-long agent on the non-blocking control channel.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(new RunCommand.ExecuteRun(RUN_ID, new RepoRef("TEST-acme", "app"),
                "https://example.invalid/TEST-acme/app.git", "main", "abc1234", "spire/x", "do the thing",
                "codex", "TEST-MODEL", "spire-agent:latest", List.of(), 60, "scm", "harness"));

        assertTrue(runtime.cancelled.isEmpty(), "an execute must not be treated as a cancel");
        assertFalse(registry.wasCancelled(RUN_ID));
    }

    @Test
    void aFinishedRunIsForgottenSoALateCancelReachesNothing() {
        // The registry holds live work only. A cancel for a finished run must not resurrect a handle
        // whose containers are already destroyed.
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);
        registry.forget(RUN_ID);

        listener().onControl(CANCEL);

        assertTrue(runtime.cancelled.isEmpty());
        assertEquals(0, registry.size());
    }

    private static final RunCommand.SteerRun STEER =
            new RunCommand.SteerRun(RUN_ID, "prefer the smaller change");

    @Test
    void aHarnessDeclaringSteerReceivesTheInstruction() {
        harness.steers = true;
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(STEER);

        assertEquals(List.of("prefer the smaller change"), runtime.steered);
    }

    @Test
    void aHarnessNotDeclaringSteerRefusesRatherThanDropping() {
        // The gate is the HARNESS's fact, not the runtime's: a one-shot agent has no session to
        // steer whatever the container could carry. An operator who steers a run and sees nothing
        // cannot tell "not supported" from "the message was lost", and the second sends them looking
        // for a broker fault that is not there.
        harness.steers = false;
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(STEER);

        assertTrue(runtime.steered.isEmpty(),
                "the instruction must not reach a runtime whose harness cannot use it");
    }

    @Test
    void steeringARunThisReplicaIsNotExecutingIsRefused() {
        // Finished, or another replica's. Either way there is nothing to steer, and the refusal is
        // said out loud rather than looking like delivery.
        harness.steers = true;

        listener().onControl(STEER);

        assertTrue(runtime.steered.isEmpty());
    }

    @Test
    void aRuntimeThatCannotDeliverDoesNotFailTheChannel() {
        // The backstop firing means a harness declared a capability its runtime does not have --
        // a deployment fault worth naming, not a reason to stop delivering every later control
        // record including the cancels.
        harness.steers = true;
        runtime.steerFails = new UnsupportedOperationException("no open input stream");
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(STEER);

        assertEquals(1, runtime.steered.size(), "the attempt was made and refused, not skipped");
    }

    @Test
    void anInstructionIsBoundedAndNeverEmpty() {
        // The same ceiling the dispatch prompt has, for the same reasons: it rides every copy of
        // the command, the dead-letter row and the transcript. An empty one would reach the agent
        // as a turn that says nothing and cost a model call.
        assertThrows(IllegalArgumentException.class,
                () -> new RunCommand.SteerRun(RUN_ID, "x".repeat(RunCommand.SteerRun.MAX_INSTRUCTION_CHARS + 1)));
        assertThrows(IllegalArgumentException.class, () -> new RunCommand.SteerRun(RUN_ID, "  "));
        assertThrows(IllegalArgumentException.class, () -> new RunCommand.SteerRun(RUN_ID, null));
    }

    @Test
    void aSteerIsRecordedWhereTheRunIsWatched() {
        // A steer changes what the agent does, so a transcript showing only the agent's own output
        // would make the change look spontaneous. An operator has to be able to see that a human
        // intervened.
        harness.steers = true;
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(STEER);

        assertEquals(List.of("STEERED"), notes.stream().map(RunEventRecord::kind).toList());
        assertEquals("prefer the smaller change", notes.getFirst().text());
    }

    @Test
    void aRefusedSteerIsRecordedToo() {
        // The half that matters more. An operator who steers a run and sees nothing on its timeline
        // cannot tell "not supported" from "the message never arrived", and the second sends them
        // looking for a broker fault that is not there.
        harness.steers = false;
        registry.register(RUN_ID, HARNESS, new RunHandle(RUN_ID, "container-abc123"), noteCollector);

        listener().onControl(STEER);

        assertEquals(List.of("STEER_REFUSED"), notes.stream().map(RunEventRecord::kind).toList());
        assertTrue(notes.getFirst().error(), "a refusal is an error line, so it stands out on the tail");
    }


}
