package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.orchestrator.work.CheckDiagnostics.Log;
import dev.codespire.secrets.SecretScrub;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One forward attempt. A step's outcome arrives after its output. */
final class CheckLogScan implements CheckLogStream.Attempt<CheckLogScan.Result> {
    private static final Pattern STEP_FAILED = Pattern.compile("^(?:\\S+Z )?##\\[error\\]Process completed with exit code \\d");
    private static final Pattern GROUP = Pattern.compile("^(?:\\S+Z )?##\\[group\\](?<command>Run )?");
    private static final Pattern SHELL = Pattern.compile("^(?:\\S+Z )?shell: \\S");
    private static final Pattern ACTION = Pattern.compile("(?:[\\w.-]+/[\\w./-]+@\\S+|\\./\\.[\\w-]+/\\S+|\\w+://\\S+)");
    private static final Pattern GROUP_END = Pattern.compile("^(?:\\S+Z )?##\\[endgroup\\]");
    private static final int MAX_READ = 768;
    // UTF-8 needs at most three bytes per UTF-16 code unit. Never retain a borrowed chunk.
    private final ByteBuffer line = ByteBuffer.allocate(3 * MAX_READ);
    private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
    private final SecretScrub scrub;
    private final Summary confirmed;
    private final Summary fallback;
    private final Summary step;
    private final Summary group;
    private boolean command;
    private boolean runner;
    private boolean marked;
    private boolean overflow;
    private boolean cr;
    private int highWater;

    CheckLogScan(SecretScrub scrub, CheckScope scope) {
        this.scrub = scrub;
        confirmed = new Summary(scope);
        fallback = new Summary(scope);
        step = new Summary(scope);
        group = new Summary(scope);
    }

    int highWaterBytes() { return highWater; }

    @Override public void accept(byte[] buffer, int length) {
        if (Thread.currentThread().isInterrupted()) return;
        for (int i = 0; i < length; i++) {
            byte b = buffer[i];
            if (b == '\r' || b == '\n') {
                if (!cr || b != '\n') endLine();
                cr = b == '\r';
            } else {
                cr = false;
                if (line.hasRemaining()) line.put(b);
                else overflow = true;
            }
        }
        highWater = Math.max(highWater, line.position());
    }

    private void endLine() {
        highWater = Math.max(highWater, line.position());
        line.flip();
        try {
            if (overflow) discardLine();
            else process(decoder.decode(line).toString());
        } catch (CharacterCodingException malformed) {
            discardLine();
        } finally {
            line.clear();
            overflow = false;
        }
    }

    /** A long command can still open a runner group. Its ASCII prefix can suppress output,
     * never supply a fact, a title or confirmation of a failed step. */
    private void discardLine() {
        boundary();
        String prefix = new String(line.array(), 0, Math.min(300, line.limit()), StandardCharsets.US_ASCII);
        Matcher start = GROUP.matcher(prefix);
        if (start.find() && start.group("command") != null) {
            closeGroup();
            command = runner = true;
        } else if (command && SHELL.matcher(prefix).find()) {
            runner = true;
        }
    }

    private void boundary() {
        step.signals.boundary();
        group.signals.boundary();
    }

    private void process(String raw) {
        if (raw.length() > MAX_READ) {
            discardLine();
            return;
        }
        if (raw.contains("##[")) {
            Matcher start = GROUP.matcher(raw);
            if (start.find()) {
                closeGroup();
                command = start.group("command") != null;
                String title = raw.substring(start.end());
                runner = command && ACTION.matcher(title).matches();
                if (!runner) (command ? group : step).read(scrub, title);
                return;
            }
            if (GROUP_END.matcher(raw).find()) {
                closeGroup();
                return;
            }
            if (!runner && STEP_FAILED.matcher(raw).find()) {
                closeGroup();
                marked = true;
                fallback.clear();
                confirmed.include(step);
                step.clear();
                return;
            }
        }
        if (command && SHELL.matcher(raw).find()) runner = true;
        if (!runner) (command ? group : step).read(scrub, raw);
    }

    /** Only the shell or an action title distinguishes the runner from a tool's "Run tests" group. */
    private void closeGroup() {
        boundary();
        if (!command) return;
        if (runner) {
            if (!marked) fallback.include(step);
            step.clear();
        } else {
            step.include(group);
        }
        group.clear();
        command = runner = false;
    }

    /** Called under the handle lock. Confirmed candidates only grow, and each ends in a newline. */
    String confirmedSince(int offset) {
        StringBuilder packed = confirmed.candidates;
        if (packed == null || offset == packed.length()) return "";
        int end = Math.min(packed.length(), offset + CheckLogStream.CHUNK_BYTES);
        return packed.substring(offset, packed.lastIndexOf("\n", end - 1) + 1);
    }

    @Override public Result finish(Stop stop) {
        if (stop == Stop.EOF) {
            if (line.position() > 0) endLine();
            closeGroup();
            if (!marked) {
                fallback.include(step);
                return fallback.result();
            }
        }
        return confirmed.result();
    }

    /** Required checks can discover a shared handle after EOF. Keep only scrubbed structural
     * candidates for that case, one per input line at most, bounded by the port's byte budget.
     * A packed sequence avoids a retained object per hit. Verify before taking the last four. */
    record Result(Log direct, String candidates, List<String> verified) {
        Result withVerified(List<String> facts) {
            return new Result(direct, candidates, List.copyOf(facts));
        }

        /** Cancellation leaves time for one bounded chunk of structural facts, never another full search. */
        Log verifiedSnapshot(RelatedCheckFacts files) {
            Log recent = related(files, Math.max(0, candidates.length() - CheckLogStream.CHUNK_BYTES));
            if (recent == null || verified.isEmpty()) return recent;
            List<String> kept = new ArrayList<>(recent.facts());
            for (String fact : verified.reversed()) {
                if (kept.size() == CheckDiagnostics.MAX_LINES) break;
                if (!kept.contains(fact)) kept.addFirst(fact);
            }
            return new Log(List.copyOf(kept), Set.of());
        }

        Log related(RelatedCheckFacts files) {
            return related(files, 0);
        }

        private Log related(RelatedCheckFacts files, int floor) {
            if (files == null) return direct.facts().isEmpty() ? Log.EMPTY : null;
            List<String> kept = new ArrayList<>();
            int end = candidates.length();
            while (end > floor && kept.size() < CheckDiagnostics.MAX_LINES && !Thread.currentThread().isInterrupted()) {
                int start = candidates.lastIndexOf('\n', end - 2) + 1;
                String fact = files.verify(candidates.substring(start, end - 1));
                if (!fact.isEmpty() && !kept.contains(fact)) kept.addFirst(fact);
                end = start;
            }
            return new Log(List.copyOf(kept), Set.of());
        }
    }

    private static final class Summary {
        private final CheckSignals signals = new CheckSignals();
        private final List<String> last = new ArrayList<>();
        private final StringBuilder candidates;

        Summary(CheckScope scope) {
            candidates = scope == CheckScope.REQUIRED ? new StringBuilder() : null;
        }

        void read(SecretScrub scrub, String raw) {
            signals.line(scrub, raw);
            String fact = CheckDiagnostics.scrubbedFact(scrub, raw);
            if (fact == null || fact.length() > CheckDiagnostics.MAX_LINE) return;
            if (!last.isEmpty() && last.getLast().equals(fact)) return;
            keep(fact);
            if (candidates != null) candidates.append(fact).append('\n');
        }

        private void keep(String fact) {
            last.remove(fact);
            if (last.size() == CheckDiagnostics.MAX_LINES) last.removeFirst();
            last.add(fact);
        }

        void include(Summary other) {
            signals.include(other.signals);
            other.last.forEach(this::keep);
            if (candidates != null) candidates.append(other.candidates);
        }

        void clear() {
            signals.clear();
            last.clear();
            if (candidates != null) candidates.setLength(0);
        }

        Result result() {
            return new Result(new Log(List.copyOf(last), signals.result()), candidates == null ? "" : candidates.toString(), List.of());
        }
    }
}
