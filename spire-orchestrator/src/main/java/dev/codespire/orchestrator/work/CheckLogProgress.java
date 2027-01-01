package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** One handle. Cancellation can race a borrowed chunk, a retry or publication of the final answer. */
final class CheckLogProgress {
    private final WorkReviewCheckRead.Ask ask;
    private final long deadline;
    private Prefix current;
    private CheckLogScan.Result best;
    private int longest;
    private Result<CheckLogScan.Result> frozen;

    CheckLogProgress(WorkReviewCheckRead.Ask ask, long deadline) {
        this.ask = ask;
        this.deadline = deadline;
    }

    synchronized Attempt<CheckLogScan.Result> start() {
        if (frozen != null) throw new CancellationException();
        current = new Prefix();
        return current;
    }

    /** Verify while the body is still arriving. Never hold the callback lock during repository checks. */
    void verify(RelatedCheckFacts files) throws InterruptedException {
        while (files != null && !Thread.currentThread().isInterrupted()) {
            Prefix prefix;
            String chunk;
            synchronized (this) {
                long left = deadline - System.nanoTime();
                if (frozen != null || left <= 0) return;
                prefix = current;
                chunk = prefix == null ? "" : prefix.scan.confirmedSince(prefix.offset);
                if (chunk.isEmpty()) {
                    TimeUnit.NANOSECONDS.timedWait(this, left);
                    continue;
                }
            }
            List<String> verified = new ArrayList<>();
            for (String candidate : chunk.lines().toList()) {
                String fact = files.verify(candidate);
                if (!fact.isEmpty()) verified.add(fact);
            }
            synchronized (this) {
                if (current == prefix && deadline - System.nanoTime() > 0) prefix.verified(chunk.length(), verified);
            }
        }
    }

    synchronized Result<CheckLogScan.Result> publish(Result<CheckLogScan.Result> result) {
        if (frozen != null) return frozen;
        if (deadline - System.nanoTime() <= 0) return timeout();
        return freeze(result);
    }

    synchronized Result<CheckLogScan.Result> timeout() {
        if (frozen != null) return frozen;
        if (current != null && current.bytes > longest) best = current.snapshot();
        return freeze(new Result<>(Stop.TIME, OptionalLong.empty(), best));
    }

    private Result<CheckLogScan.Result> freeze(Result<CheckLogScan.Result> result) {
        current = null;
        best = null;
        frozen = result;
        notifyAll();
        return frozen;
    }

    private final class Prefix implements Attempt<CheckLogScan.Result> {
        private final CheckLogScan scan = new CheckLogScan(ask.scrub(), ask.scope());
        private int bytes;
        private int offset;
        private final CheckDiagnostics.Facts verified = new CheckDiagnostics.Facts();

        private void verified(int length, List<String> facts) {
            offset += length;
            facts.forEach(verified::keep);
        }

        private CheckLogScan.Result snapshot() {
            return scan.finish(Stop.TIME).withVerified(verified.detach());
        }

        @Override public void accept(byte[] buffer, int length) {
            synchronized (CheckLogProgress.this) {
                if (current != this || deadline - System.nanoTime() <= 0) return;
                scan.accept(buffer, length);
                bytes += length;
                CheckLogProgress.this.notifyAll();
            }
        }

        @Override public CheckLogScan.Result finish(Stop stop) {
            synchronized (CheckLogProgress.this) {
                if (current != this) return null;
                if (bytes == 0 && stop == Stop.TIME) {
                    current = null;
                    return null;
                }
                // EOF can enable whole-log fallback. Never use that fallback for a cancelled call.
                CheckLogScan.Result confirmed = snapshot();
                if (bytes > longest) {
                    best = confirmed;
                    longest = bytes;
                }
                current = null;
                return stop == Stop.EOF ? scan.finish(stop).withVerified(confirmed.verified()) : confirmed;
            }
        }
    }
}
