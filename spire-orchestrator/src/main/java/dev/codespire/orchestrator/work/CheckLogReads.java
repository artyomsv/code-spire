package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.contract.scm.CheckRun;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Completion is independent of diagnostics, including for a log with no confirmed facts. */
final class CheckLogReads {
    private final DiffSource source;
    private final WorkReviewCheckRead.Ask ask;
    private final Map<String, CheckLogNotice.Size> sizes = new ConcurrentHashMap<>();

    CheckLogReads(DiffSource source, WorkReviewCheckRead.Ask ask) {
        this.source = source;
        this.ask = ask;
    }

    boolean truncated(String ref) {
        CheckLogNotice.Size size = ref == null ? null : sizes.get(ref);
        return size != null && size.oversized();
    }

    String warning(String ref) {
        return truncated(ref) ? "Log was not read to the end because of the size limit (" + ask.logKib() + " KiB)." : "";
    }

    CheckLogScan.Result scan(CheckRun job) {
        var request = new CheckLogStream.Request(ask.repo(), job, ask.logKib() * 1024);
        var result = source.streamCheckLog(request, () -> new CheckLogScan(ask.scrub(), ask.scope() == CheckScope.REQUIRED));
        if (result.stop() != Stop.EOF && result.stop() != Stop.SIZE) return null;
        sizes.put(job.logRef(), CheckLogNotice.Size.of(result));
        return result.value();
    }

    CheckLogNotice notice(int expected) {
        CheckLogNotice notice = CheckLogNotice.of(ask.head(), ask.logKib(), List.copyOf(sizes.values()));
        if (notice == null || notice.oversized() == 0 && notice.logs() != expected) return null;
        return notice;
    }
}
