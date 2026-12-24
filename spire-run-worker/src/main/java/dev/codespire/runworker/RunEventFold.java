package dev.codespire.runworker;

import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What the launcher keeps of an agent's event stream: a fold, not a list.
 *
 * <p>The version this replaces accumulated every parsed event in a {@code CopyOnWriteArrayList}.
 * The agent writes to that stream at {@code danger-full-access}, so its volume is the agent's to
 * choose, and nothing capped it; and that list copies its whole backing array on every add, so N
 * events cost O(N²) — on a worker shared by every concurrent run. One chatty run degraded every
 * other run on the replica.
 *
 * <p>What the adapters actually read from a summary is small and known: {@code classify} asks
 * whether any output was seen at all, and {@code usage} walks the {@code Usage} events in order to
 * take the latest cumulative report and to notice a total that shrank. So the fold keeps the usage
 * events, bounded, one flag, the first state change with a detail, and the last {@code error} and {@code result} state changes; every
 * other event is counted and dropped.
 *
 * <p>The {@code result} state is how an arm whose stream ends with a verdict line says the model failed even when the
 * process exits 0 (Claude Code's {@code "is_error":true}, measured with {@code "subtype":"success"}). Dropped here, an
 * error result would classify on the exit code alone and succeed. Only the last is kept, since a later verdict
 * replaces an earlier one; the replaced one counts as dropped.
 *
 * <p>The first state change is where a harness names its session, and the last {@code error} is why it stopped: both are
 * read into the failure's detail. Dropped here, a prompt the vendor flagged read only "exit 1" (2026-12-18).
 *
 * <p><b>The bound holds the FIRST usage events and always the latest.</b> The usage reading depends
 * on order — a later total smaller than an earlier one marks the run unreconciled — so dropping the
 * middle keeps both ends of the comparison the adapter makes. A harness reports usage once per
 * turn; the cap is orders of magnitude above what a real run produces, and a stream that exceeds it
 * is not a harness talking.
 */
final class RunEventFold {

    static final int MAX_USAGE_EVENTS = 1_000;

    /** The state an arm's verdict line is reported under; neutral, so no arm is named here. */
    static final String RESULT_STATE = "result";

    /** The state an arm reports an error line under. */
    static final String ERROR_STATE = "error";

    private final List<RunEvent.Usage> usage = new ArrayList<>();
    private RunEvent.Usage latestBeyondCap;
    private RunEvent.StateChange opening;
    private RunEvent.StateChange error;
    private RunEvent.StateChange result;
    /** The harness's last whole report of its failure: a later one replaces every part, so no two are ever mixed. */
    private RunEvent.Reported reported;
    private boolean sawAnyOutput;
    private long dropped;
    /** The harness's last final message ({@code HarnessAdapter.finalMessage}), read only by a reply with no file. */
    private String finalMessage;
    /** Whether a tool call wrote the answer file ({@link AnswerFile#writtenBy}): the agent tried to deliver there. */
    private boolean answerFileTried;

    synchronized void accept(RunEvent event) {
        switch (event) {
            case RunEvent.Usage u -> {
                if (usage.size() < MAX_USAGE_EVENTS) {
                    usage.add(u);
                } else {
                    latestBeyondCap = u;
                    dropped++;
                }
            }
            case RunEvent.Output o -> sawAnyOutput = true;
            case RunEvent.StateChange s when RESULT_STATE.equals(s.state()) -> {
                if (result != null) {
                    dropped++;
                }
                result = s;
            }
            case RunEvent.StateChange s when ERROR_STATE.equals(s.state()) -> {
                if (error != null) {
                    dropped++;
                }
                error = s;
            }
            case RunEvent.Reported r -> {
                if (reported != null) {
                    dropped++;
                }
                reported = r;
            }
            case RunEvent.StateChange s when opening == null && !s.detail().isBlank() -> opening = s;
            case RunEvent.ToolUse t -> {
                // Only the summary is read, cut at 2,000 characters: a write past the cut is not seen.
                answerFileTried |= AnswerFile.writtenBy(t.tool(), t.summary());
                dropped++;
            }
            default -> dropped++;
        }
    }

    synchronized RunEventSummary summary() {
        List<RunEvent> events = new ArrayList<>();
        if (opening != null) {
            events.add(opening);
        }
        events.addAll(usage);
        if (latestBeyondCap != null) {
            events.add(latestBeyondCap);
        }
        if (error != null) {
            events.add(error);
        }
        if (result != null) {
            events.add(result);
        }
        if (reported != null) {
            events.add(reported);
        }
        return new RunEventSummary(events, sawAnyOutput);
    }

    /** A later final message replaces an earlier one: the last thing the agent said is its answer. */
    synchronized void noteFinalMessage(String text) {
        finalMessage = text;
    }

    /**
     * The last final message of an agent that never wrote the answer file in a tool call. Empty once it did: it tried
     * to deliver there, so its last message is a note about the file, never the reply. Only naming the file (a
     * {@code printenv} of its variable) is not a write and keeps the message.
     */
    synchronized Optional<String> undeliveredMessage() {
        return answerFileTried ? Optional.empty() : Optional.ofNullable(finalMessage);
    }

    /** Events not carried into the summary, for the log: never a reason to fail the run. */
    synchronized long dropped() {
        return dropped;
    }
}
