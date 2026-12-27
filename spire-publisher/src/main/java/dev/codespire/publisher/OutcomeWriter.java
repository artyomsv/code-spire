package dev.codespire.publisher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.workspace.ChangedPath;
import dev.codespire.secrets.SecretScrub;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * One JSON line per outcome, on stdout.
 *
 * <p>The worker reads this from the container's log stream. Nothing is extracted from the pod and
 * nothing is written to a shared volume (ADR-039) — the publisher writes to no volume at all, which
 * is what lets {@code /handoff} be mounted read-only to it.
 */
public final class OutcomeWriter {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The longest line the run worker receives whole: {@code DockerRunRuntime.MAX_LINE_CHARS}, which delivers a longer
     * one clipped, and {@code PublisherOutcome} skips a clipped line it cannot parse. The artifact's 32 KiB file cap
     * counts bytes, and JSON escaping can grow them up to six times, so the line is checked as well.
     */
    static final int MAX_LINE_CHARS = 64 * 1024;

    /**
     * C0 control characters other than newline and tab, which Jackson escapes as six characters each. The orchestrator
     * strips them from untrusted text anyway (amendment 13); dropping them here keeps an artifact full of copied
     * terminal colour codes inside one line.
     */
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("[\\x00-\\x08\\x0B-\\x1F]");

    private final PrintStream out;

    /**
     * Removes the credential from every failure detail, in each form it can be rendered in.
     *
     * <p>Shared with the run worker rather than hand-rolled here. The two copies had drifted:
     * this one had no length floor, redacted in no particular order, and handled a single
     * credential, while the worker's did all three — and this is the container holding the git
     * WRITE token.
     *
     * <p>The shared class briefly imposed a length floor that this copy never had, which silently
     * stopped scrubbing a short forge password — Gitea and Forgejo issue them. That floor is gone
     * (see {@link SecretScrub#MIN_PLAUSIBLE_SECRET_LENGTH}), so the consolidation now loses this
     * copy nothing at all and gains it ordering, multiple credentials, and one place to fix.
     */
    private final SecretScrub scrub;

    /** What {@link #scrub} was made from, so {@link #hiding} can add to it. */
    private final List<SecretScrub.Credential> hidden;

    /**
     * Whether a push was reported, shared by every writer made from this one. Each failure repeats it, because the line of
     * an earlier push can be lost, and the end alone does not say whether something reached the forge before.
     */
    private final AtomicBoolean hasPushed;

    public OutcomeWriter() {
        this(System.out);
    }

    /** Injectable so a test can read what was written instead of scraping a real stdout. */
    public OutcomeWriter(PrintStream out) {
        this(out, List.of(), new AtomicBoolean());
    }

    /**
     * @param secret the git credential, so no failure detail can carry it — a transport exception
     *               quotes the URL it tried, and this line is what the worker records as the run's
     *               failure. Refusing userinfo in the URI is the front door; this is the one behind it.
     */
    public OutcomeWriter(PrintStream out, String secret) {
        this(out, null, secret);
    }

    public OutcomeWriter(PrintStream out, String username, String secret) {
        this(out, List.of(new SecretScrub.Credential(username, secret)), new AtomicBoolean());
    }

    private OutcomeWriter(PrintStream out, List<SecretScrub.Credential> hidden, AtomicBoolean hasPushed) {
        this.out = out;
        this.hidden = hidden;
        this.hasPushed = hasPushed;
        this.scrub = SecretScrub.of(hidden);
    }

    /** The same writer, which also removes these: a signed link and the key of a finished build. */
    OutcomeWriter hiding(List<SecretScrub.Credential> more) {
        List<SecretScrub.Credential> all = new ArrayList<>(hidden);
        all.addAll(more);
        return new OutcomeWriter(out, List.copyOf(all), hasPushed);
    }

    /** A writer to another stream, which removes the same secrets. */
    OutcomeWriter to(PrintStream other) {
        return new OutcomeWriter(other, hidden, hasPushed);
    }

    /** Writes the lines that a writer {@link #to} another stream wrote there. */
    void copy(String lines) {
        lines.lines().forEach(this::emit);
    }

    /** The bundle that rebuilds the head alone, named by its SHA-256: the one that may go to the build store. */
    void storeBundle(String head, String sha256) {
        write(entry("event", "store_bundle", "head", head, "sha256", sha256));
    }

    /** The finished build is in the build store. */
    void stored(long bytes) {
        write(entry("event", "stored", "bytes", bytes));
    }

    /** The finished build did not go to the build store. It stays where it was. */
    void storeFailed(String cause) {
        write(entry("event", "store_failed", "cause", cause));
    }

    public void pushed(String ref, List<ChangedPath> changed) {
        hasPushed.set(true);
        write(entry("event", "pushed", "ref", ref, "changed", describe(changed)));
    }

    /** The agent ended and left no readable bundle. Said, because silence would read the same as a log that was lost. */
    public void nothingToPublish() {
        write(entry("event", "nothing_to_publish"));
    }

    /** Trusted publisher observation; the checkpoint remains unpublished. */
    public void checkpoint(String head, List<ChangedPath> changed) {
        write(entry("event", "checkpoint", "head", head, "changed", describe(changed)));
    }

    /** A held plan step that committed nothing (M4 slice 3, §6.7): its checkpoint is where it started. */
    public void emptyCheckpoint(String head) {
        write(entry("event", "checkpoint", "head", head, "changed", List.of(), "empty", true));
    }

    /** The verify workspace holds exactly {@code head} (M4, {@code spire-verify-prepare}). */
    public void prepared(String head) {
        write(entry("event", "prepared", "head", head));
    }

    /**
     * @param blocked every refused path WITH what happened to it — "ci.yml was blocked" does not
     *                tell an operator whether the factory edited that workflow or deleted it
     */
    public void refused(List<ChangedPath> blocked, List<ChangedPath> changed) {
        write(entry("event", "gate_refused", "blocked", describe(blocked), "changed", describe(changed)));
    }

    /**
     * The agent's artifact, read from the handoff (M4 slice 3), without its control characters. Text that would pass
     * {@link #MAX_LINE_CHARS} once escaped goes out as ordered {@code artifact_part} lines instead (harness reviews,
     * step 4), each well under the cap: a review answer of 256 KiB cannot travel as one line, and refusing it would lose
     * a paid answer.
     */
    public void artifact(String text) {
        // Controls go first: a credential split by an escape byte would otherwise pass the scrub and close up after it.
        // And the whole text is scrubbed before it is cut, so no part boundary can split a credential past the scrub.
        String cleaned = scrub.clean(CONTROL_CHARACTERS.matcher(text).replaceAll(""));
        String line = serialise(entry("event", "artifact", "text", cleaned));
        if (line.length() <= MAX_LINE_CHARS) {
            emit(line);
            return;
        }
        List<String> parts = ArtifactPartition.split(cleaned);
        for (int index = 0; index < parts.size(); index++) {
            emit(partLine(index, parts.size(), parts.get(index)));
        }
    }

    /** One part of an artifact, numbered from 0 and naming the count, so the run worker can refuse a gap or a repeat. */
    static String partLine(int index, int count, String text) {
        return serialise(entry("event", "artifact_part", "index", index, "count", count, "text", text));
    }

    /** The agent's step summary, as the JSON text it wrote; parsed and capped by the run worker. */
    public void stepSummary(String json) {
        write(entry("event", "step_summary", "json", scrub.clean(json)));
    }

    /** A read-only run that committed anyway: {@code bundles} were left on the handoff and none was read. */
    public void repositoryChanged(int bundles) {
        write(entry("event", "repository_changed", "bundles", bundles));
    }

    /** A handoff file that was not read, and why ({@code SYMLINK}, {@code NOT_REGULAR}, ...). */
    public void handoffFileRefused(String file, String why) {
        write(entry("event", "handoff_file_refused", "file", file, "why", why));
    }

    /** Only the repair loop can attest that it read back the original lease after the final refusal. */
    void refusalOnOriginalHead(String category) {
        write(entry("event", "failed", "cause", "PUSH_REJECTED", "detail", refusalCategory(category), "unchanged", true));
    }

    void transportOnOriginalHead() {
        write(entry("event", "failed", "cause", "PUSH_TRANSPORT_FAILED",
                "detail", "The forge connection failed", "unchanged", true));
    }

    public void failed(String cause, String detail) {
<<<<<<< HEAD
        String safe = switch (cause) {
            case "PUSH_REJECTED", "REFUSAL_UNRESOLVED" -> refusalCategory(detail);
            case "PUSH_FAILED", "PUSH_TRANSPORT_FAILED" -> "The forge connection failed";
            case "NON_FAST_FORWARD", "REMOTE_HEAD_MOVED" -> "The destination changed or disappeared";
            default -> scrub.clean(detail);
        };
        write(entry("event", "failed", "cause", cause, "detail", safe));
    }

    private static String refusalCategory(String detail) {
        return switch (detail) {
            case "INTERNAL", "POLICY", "ACCESS" -> detail;
            case null, default -> "UNKNOWN";
        };
=======
        write(entry("event", "failed", "cause", cause, "detail", scrub.clean(detail), "pushedBefore", hasPushed.get()));
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    private static List<Map<String, String>> describe(List<ChangedPath> paths) {
        return paths.stream()
                .map(path -> Map.of("path", path.path(), "kind", path.kind().name()))
                .toList();
    }

    private static Map<String, Object> entry(Object... keyValues) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            payload.put((String) keyValues[i], keyValues[i + 1]);
        }
        return payload;
    }

    private void write(Map<String, Object> payload) {
        emit(serialise(payload));
    }

    private static String serialise(Map<String, Object> payload) {
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            // A publisher that cannot describe what it did is still a publisher that pushed. Never
            // crash here: the alternative is losing the push AND the report. Only serialization can
            // fail here -- println on a PrintStream swallows its own errors by contract.
            return "{\"event\":\"failed\",\"cause\":\"REPORT_FAILED\"}";
        }
    }

    private void emit(String line) {
        out.println(line);
        out.flush();
    }
}
