package dev.codespire.runworker;

import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.runtime.RunHandle;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * The runs this replica is executing right now, so a cancel can reach one.
 *
 * <p>The command channel is deliberately blocking: a run holds one of its few slots for the run's
 * whole duration. So a cancel arriving on that channel would wait for a free slot, which may be the
 * slot of the very run it cancels, and take effect when that run had already finished. Control rides
 * its own topic into a listener beside the executor, and this is the map that lets the two meet.
 *
 * <p><b>In memory, and deliberately not durable.</b> A handle is only useful to the process holding
 * the containers; a restarted replica cannot cancel a run it is no longer executing, and its stale
 * lease makes the sandbox the orphan watchdog's problem instead. Persisting the map would invite a
 * cancel to be delivered to a replica that could not act on it while looking as though it had.
 *
 * <p>The cancellation is recorded as well as acted on, because stopping the containers and saying
 * WHY the run ended are two different facts. Without the flag the launcher classifies the killed
 * agent as an ordinary non-zero exit, and an operator who cancelled a run is told it failed.
 */
@ApplicationScoped
public class RunRegistry {

    private final Map<String, LiveRun> live = new ConcurrentHashMap<>();

    /**
     * Held builds with no owner that the watchdog stops at this moment. Guarded by itself, and never held during a call
     * to the runtime.
     */
    private final Set<String> unownedStops = new HashSet<>();

    /** Who says a read-only run's one terminal result. */
    private enum Answer { OPEN, OWN_THREAD, STOP }

    /**
     * The runs that end with their worker and began here, and who took each one's terminal result: the read-only runs
     * (reviews, specifications and plans), a pushing run on an arm that publishes after the agent, and any run whose
     * result is {@link #decided}.
     */
    private final Map<String, AtomicReference<Answer>> readOnlyRuns = new ConcurrentHashMap<>();

    /** Who pays for each of {@link #readOnlyRuns} that names a payer: a stopping worker's report is charged too. */
    private final Map<String, HarnessPayer> payers = new ConcurrentHashMap<>();

    private volatile boolean stopping;

    /** Record a run's sandbox, its harness and its transcript, from the moment the unit exists. */
    public void register(String runId, String harness, RunHandle handle, RunNotes notes) {
        live.put(runId, new LiveRun(handle, harness, notes, false));
    }

    /**
     * Record a held build that is used again, unless the watchdog stops what is left of it right now: that stop would
     * reach the new user's process too. Only a user of this same build waits.
     *
     * @param longest how long to wait for that stop; zero asks once
     * @return false when it did not end in time, or the thread was interrupted: nothing is recorded, and the caller must
     *         start nothing
     */
    boolean registerKept(String runId, LiveRun run, Duration longest) {
        long deadline = System.nanoTime() + longest.toNanos();
        synchronized (unownedStops) {
            while (unownedStops.contains(runId)) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) {
                    return false;
                }
                try {
                    unownedStops.wait(left);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            live.put(runId, run);
            return true;
        }
    }

    /**
     * Run {@code stop} for a held build that nobody here executes. {@link #registerKept} lets no user in until it ends.
     *
     * @return false when somebody executes the run: nothing was stopped
     */
    boolean stopUnowned(String runId, Runnable stop) {
        synchronized (unownedStops) {
            if (live.containsKey(runId) || !unownedStops.add(runId)) {
                return false;
            }
        }
        try {
            stop.run();
            return true;
        } finally {
            synchronized (unownedStops) {
                unownedStops.remove(runId);
                unownedStops.notifyAll();
            }
        }
    }

    /**
     * Everything about a live run, read ONCE.
     *
     * <p>This replaced a pair of lookups — a handle, then separately the harness name — and the pair
     * was a defect rather than a tidiness point. A run reaching its terminal path between the two
     * reads made the second answer null, the harness registry rejected that with an
     * {@code IllegalArgumentException}, and it escaped the control listener into a channel configured
     * to IGNORE failures: the record was dropped with no log line and no transcript note, which is
     * precisely the silence that listener exists to remove. A map entry cannot half-exist, so one
     * read cannot race itself.
     */
    public Optional<LiveRun> liveRun(String runId) {
        return Optional.ofNullable(live.get(runId));
    }

    /** This run's sandbox, without marking anything. Empty when this replica is not running it. */
    public Optional<RunHandle> find(String runId) {
        return Optional.ofNullable(live.get(runId)).map(LiveRun::handle);
    }

    /**
     * Mark a run cancelled and hand back its sandbox.
     *
     * <p>Empty means this replica is not executing that run: a cancel that arrived after the run
     * finished, a duplicate, or one for a run another replica owns. All three are harmless and none
     * is an error — a control channel that failed on a late cancel would stop delivering the ones
     * that still matter.
     */
    public Optional<LiveRun> cancel(String runId) {
        return Optional.ofNullable(live.computeIfPresent(runId, (id, run) -> run.asCancelled()));
    }

    /**
     * Whether this run was cancelled while it was executing.
     *
     * <p>Read at the terminal result, before {@link #forget}, so the killed agent's non-zero exit is
     * reported as a cancellation rather than as a failure. An operator who stopped a run must not be
     * told it broke.
     */
    public boolean wasCancelled(String runId) {
        LiveRun run = live.get(runId);
        return run != null && run.cancelled();
    }

    /** Drop a finished run. Called on every terminal path, so the map holds only live work. */
    public void forget(String runId) {
        live.remove(runId);
        readOnlyRuns.remove(runId);
        payers.remove(runId);
    }

    /**
     * A read-only run starts here, before its unit exists, so a stopping worker can answer for it.
     *
     * <p>Recorded before the flag is read, as {@link #stop} sets the flag before {@link #unanswered} is read: whichever
     * comes second sees the other, so no run starts that the stop did not see.
     */
    void begin(String runId, HarnessPayer payer) {
        // First, so the stop never sees an open run whose payer is not here yet.
        if (payer != null) {
            payers.put(runId, payer);
        }
        begin(runId);
    }

    /** A run whose command names no payer. */
    void begin(String runId) {
        readOnlyRuns.put(runId, new AtomicReference<>(Answer.OPEN));
        if (stopping) {
            throw new IllegalStateException("the run worker is stopping, so no unit is created");
        }
    }

    /**
     * The run's own thread takes its one answer, as soon as its agent has ended, and keeps it: asking again is the same
     * answer. False once the stop took it. A run that never began, such as a build, may always answer.
     */
    boolean answer(String runId) {
        AtomicReference<Answer> answer = readOnlyRuns.get(runId);
        return answer == null || answer.compareAndSet(Answer.OPEN, Answer.OWN_THREAD)
                || answer.get() == Answer.OWN_THREAD;
    }

    /**
     * A run that did not begin here has its result, and its unit goes next. Its own thread keeps the answer from now on:
     * a stop waits for it, leaves it alone, and keeps a unit that is not removed yet.
     */
    void decided(String runId) {
        readOnlyRuns.putIfAbsent(runId, new AtomicReference<>(Answer.OWN_THREAD));
    }

    /** Whether the stopping worker answers for this run. */
    boolean stopAnswers(String runId) {
        AtomicReference<Answer> answer = readOnlyRuns.get(runId);
        return answer != null && answer.get() == Answer.STOP;
    }

    /**
     * Whether the unit of a run that a stop waits for stays for the next worker: the stop answers for the run, or the
     * worker stops and the run's own result is not out yet. A unit removed before its result is out leaves nothing that names the run.
     */
    boolean keepsUnit(String runId) {
        AtomicReference<Answer> answer = readOnlyRuns.get(runId);
        return answer != null && (stopping || answer.get() == Answer.STOP);
    }

    /** Whether a run's own thread took its answer and has not finished with it. */
    boolean isReporting() {
        return readOnlyRuns.values().stream().anyMatch(answer -> answer.get() == Answer.OWN_THREAD);
    }

    /** The stopping worker takes it instead: false for a run that answered, and for one that is over. */
    boolean answerIfOpen(String runId) {
        AtomicReference<Answer> answer = readOnlyRuns.get(runId);
        return answer != null && answer.compareAndSet(Answer.OPEN, Answer.STOP);
    }

    /** Who pays for a read-only run that began here; empty when its command named nobody. */
    Optional<HarnessPayer> payerOf(String runId) {
        return Optional.ofNullable(payers.get(runId));
    }

    /** The read-only runs that began here and have not answered. */
    Set<String> unanswered() {
        return readOnlyRuns.entrySet().stream().filter(run -> run.getValue().get() == Answer.OPEN).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** The process is stopping: no further run is taken. */
    void stop() {
        stopping = true;
    }

    boolean isStopping() {
        return stopping;
    }

    /**
     * Whether a stop leaves this run as it is, for the next worker's recovery: a build, a check, or a pushing run whose
     * publisher works beside its agent. The runs that {@link #begin} are not, nor is one whose result is
     * {@link #decided}: the stop answers for them, or waits for their own answer ({@link ReadOnlyRunShutdown}).
     */
    boolean isAbandoned(String runId) {
        return stopping && !readOnlyRuns.containsKey(runId);
    }

    /**
     * Whether this process is executing this run right now.
     *
     * <p>The orphan watchdog's exemption, and the only one that cannot be wrong. The heartbeat is
     * best-effort — a lease write that fails is logged and skipped — so a database outage longer
     * than the staleness window ages every lease this replica holds while its runs carry on
     * working perfectly well. This fact is local and exact.
     */
    public boolean isExecuting(String runId) {
        return live.containsKey(runId);
    }

    /** How many runs this replica believes it is executing. For the health surface and for tests. */
    public int size() {
        return live.size();
    }

    /**
     * One live run.
     *
     * <p>{@code harness} is recorded rather than re-read from the command, because control arrives on
     * its own topic carrying only a run id — and the capability deciding whether an instruction may
     * be delivered is the HARNESS's fact, not the runtime's. {@code notes} is this run's transcript,
     * so a control action joins the same numbered stream the agent's own output is written to rather
     * than a second one that would collide with it.
     */
    public record LiveRun(RunHandle handle, String harness, RunNotes notes, boolean cancelled) {

        LiveRun asCancelled() {
            return new LiveRun(handle, harness, notes, true);
        }
    }
}
