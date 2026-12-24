package dev.codespire.harness.codex;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.harness.FailureCause;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** What Codex's exit code and its events say about how a run ended. */
final class CodexOutcomes {

    /** The state {@link CodexAdapter#parse} gives Codex's documented failure envelope. */
    static final String ERROR_STATE = "error";

    /** Codex's first event; {@link CodexAdapter#parse} keeps its session id as the detail. */
    static final String THREAD_STARTED = "thread.started";

    /** How much of an error is worth reading in one line of a failure. */
    private static final int MAX_ERROR_CHARS = 400;

    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");

    /** This module's own code for a sign-in that failed: Codex never ran, so it reported none. The dashboard reads it. */
    static final String LOGIN_FAILED_CODE = "codex_login_failed";

    private static final ObjectMapper JSON = new ObjectMapper();

    private CodexOutcomes() {
    }

    /** An event {@link #of} reads back: its envelope as the state, and the text that matters as the detail. */
    static Optional<RunEvent> state(Instant at, String envelope, String detail) {
        return Optional.of(new RunEvent.StateChange(at, envelope, detail));
    }

    /**
     * An error line's events with one more: the vendor's error whole. The timeline's line is cut, and a cut can divide a
     * credential that the run worker's scrub then no longer finds.
     */
    static List<RunEvent> withReport(List<RunEvent> events, String line) {
        if (events.isEmpty() || !(events.getFirst() instanceof RunEvent.StateChange change)
                || !change.state().equals(ERROR_STATE)) {
            return events;
        }
        return List.of(change, new RunEvent.Reported(change.at(), VendorError.in(messageOf(line)).asReport()));
    }

    private static String messageOf(String line) {
        try {
            return JSON.readTree(line).path("message").asText("");
        } catch (JsonProcessingException unreadable) {
            return "";
        }
    }

    static TerminalOutcome of(int exitCode, RunEventSummary seen) {
        if (exitCode == 0) {
            return TerminalOutcome.success("codex exec completed");
        }
        if (exitCode == CodexLogin.LOGIN_FAILED) {
            // Distinct from every other failure and from "the model said nothing": the harness
            // never started, so nothing about the model or the work item is implicated. The first
            // live dispatch spent its diagnosis on the model because this case had no name.
            return TerminalOutcome.failure(FailureCause.HARNESS_EXIT_NONZERO,
                    "codex login failed with the run's credential (a key or a sign-in file), so the harness never ran",
                    new ReportedFailure(LOGIN_FAILED_CODE, "Codex could not sign in with the run's credential.", ""));
        }
        ReportedFailure reported = reported(seen);
        if (!seen.sawAnyOutput()) {
            // Distinct and nameable: the model spent its whole budget and said nothing. Reported as
            // a generic non-zero exit it reads as an infrastructure fault, and the operator looks
            // in the wrong place.
            return TerminalOutcome.failure(FailureCause.NO_MODEL_RESPONSE,
                    "exit " + exitCode + ", no output" + joined(reported), reported);
        }
        return TerminalOutcome.failure(FailureCause.HARNESS_EXIT_NONZERO,
                "exit " + exitCode + joined(reported), reported);
    }

    /** What Codex reported, in parts: its last error, and the session a report to the vendor names. */
    static ReportedFailure reported(RunEventSummary seen) {
        ReportedFailure error = seen.reported().orElseGet(() -> VendorError.in(lastError(seen)).asReport());
        return new ReportedFailure(error.code(), error.message(), session(seen));
    }

    /** The same facts as one line for the detail, which a log and an older dashboard read. */
    private static String joined(ReportedFailure reported) {
        String separator = reported.code().isEmpty() || reported.message().isEmpty() ? "" : ": ";
        String readable = (reported.code() + separator + reported.message()).replaceAll("\\s+", " ").strip();
        String error = readable.isEmpty() ? "" : "; codex reported: " + (readable.length() <= MAX_ERROR_CHARS ? readable
                : readable.substring(0, MAX_ERROR_CHARS) + "…");
        return reported.sessionId().isEmpty() ? error : error + "; codex session: " + reported.sessionId();
    }

    /** The session id Codex gave the run, or the empty text. */
    private static String session(RunEventSummary seen) {
        for (RunEvent event : seen.events()) {
            if (event instanceof RunEvent.StateChange change && change.state().equals(THREAD_STARTED)) {
                // The first one is Codex's own; the agent can write to the same output later.
                return SESSION_ID.matcher(change.detail()).matches() ? change.detail() : "";
            }
        }
        return "";
    }

    /**
     * The last error Codex reported, or the empty text. A vendor that refuses the request says
     * why here and nowhere else: without it a key the vendor bars from Codex read only "exit 1, no output", and a review
     * whose later request OpenAI flagged read only "exit 1".
     */
    private static String lastError(RunEventSummary seen) {
        String last = "";
        for (RunEvent event : seen.events()) {
            if (event instanceof RunEvent.StateChange change && change.state().equals(ERROR_STATE)) {
                last = change.detail();
            }
        }
        return last;
    }

    /**
     * The vendor's own error body is JSON inside the message: its code and its sentence, each when it is there. A text that
     * holds neither is kept as it came.
     */
    private record VendorError(String code, String message) {

        static VendorError in(String message) {
            try {
                JsonNode error = JSON.readTree(message).path("error");
                VendorError named = new VendorError(error.path("code").asText("").strip(),
                        error.path("message").asText("").strip());
                return named.code().isEmpty() && named.message().isEmpty() ? new VendorError("", message) : named;
            } catch (JsonProcessingException plainText) {
                return new VendorError("", message);
            }
        }

        ReportedFailure asReport() {
            return new ReportedFailure(code, message, "");
        }
    }
}
