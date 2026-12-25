package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Measure each fetched tail before either scan so a timeout cannot lose its size. */
final class CheckLogReads {
    private final DiffSource source;
    private final WorkReviewCheckRead.Ask ask;
    private final Queue<CheckLogNotice.Size> sizes = new ConcurrentLinkedQueue<>();
    private final Set<String> truncated = ConcurrentHashMap.newKeySet();

    CheckLogReads(DiffSource source, WorkReviewCheckRead.Ask ask) {
        this.source = source;
        this.ask = ask;
    }

    boolean truncated(String ref) { return truncated.contains(ref); }

    String lines(CheckRun job) {
        int limit = ask.logKib() * 1024;
        LogTail tail = source.fetchCheckLogTail(ask.repo(), job, limit);
        if (tail == null) return null;
        CheckLogNotice.Size size = CheckLogNotice.Size.of(tail, limit);
        sizes.add(size);
        if (size.oversized()) truncated.add(job.logRef());
        if (!CheckDiagnostics.readable(tail)) return null;
        return size.oversized() ? CheckLogScan.fromFirstWholeLine(tail.text()) : tail.text();
    }

    CheckLogNotice notice(int expected) {
        CheckLogNotice notice = CheckLogNotice.of(ask.head(), ask.logKib(), List.copyOf(sizes));
        if (notice == null || notice.oversized() == 0 && notice.logs() != expected) return null;
        return notice;
    }
}
