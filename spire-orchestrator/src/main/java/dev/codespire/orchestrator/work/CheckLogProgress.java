package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckLogStream.Result;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;

/** One handle. Cancellation can race a borrowed chunk, a retry or publication of the final answer. */
final class CheckLogProgress {
    private final WorkReviewCheckRead.Ask ask;
    private final long deadline;
    private Prefix current;
    private CheckLogScan.Result best;
    private int longest = -1;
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

    synchronized Result<CheckLogScan.Result> publish(Result<CheckLogScan.Result> result) {
        if (frozen != null) return frozen;
        if (deadline - System.nanoTime() <= 0) return timeout();
        return freeze(result);
    }

    synchronized Result<CheckLogScan.Result> timeout() {
        if (frozen != null) return frozen;
        if (current != null && current.bytes > longest) best = current.scan.finish(Stop.TIME);
        return freeze(new Result<>(Stop.TIME, OptionalLong.empty(), best));
    }

    private Result<CheckLogScan.Result> freeze(Result<CheckLogScan.Result> result) {
        current = null;
        best = null;
        frozen = result;
        return frozen;
    }

    private final class Prefix implements Attempt<CheckLogScan.Result> {
        private final CheckLogScan scan = new CheckLogScan(ask.scrub(), ask.scope());
        private int bytes;

        @Override public void accept(byte[] buffer, int length) {
            synchronized (CheckLogProgress.this) {
                if (current != this || deadline - System.nanoTime() <= 0) return;
                scan.accept(buffer, length);
                bytes += length;
            }
        }

        @Override public CheckLogScan.Result finish(Stop stop) {
            synchronized (CheckLogProgress.this) {
                if (current != this) return null;
                // EOF can enable whole-log fallback. Never use that fallback for a cancelled call.
                CheckLogScan.Result confirmed = scan.finish(Stop.TIME);
                if (bytes > longest) {
                    best = confirmed;
                    longest = bytes;
                }
                current = null;
                return stop == Stop.EOF ? scan.finish(stop) : confirmed;
            }
        }
    }
}
