package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Stop;
import dev.codespire.contract.scm.CheckRun;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Completion is independent of diagnostics, including for a log with no confirmed facts. */
final class CheckLogReads {
    private final DiffSource source;
    private final WorkReviewCheckRead.Ask ask;
    private final Map<String, CheckLogNotice.Size> sizes = new ConcurrentHashMap<>();
    private final Map<String, CheckLogProgress> progressByRef = new ConcurrentHashMap<>();
    private final Set<String> timeouts = ConcurrentHashMap.newKeySet();

    CheckLogReads(DiffSource source, WorkReviewCheckRead.Ask ask) {
        this.source = source;
        this.ask = ask;
    }

    boolean timedOut(String ref) { return ref != null && timeouts.contains(ref); }

    boolean timedOut() { return !timeouts.isEmpty(); }

    boolean truncated(String ref) {
        CheckLogNotice.Size size = ref == null ? null : sizes.get(ref);
        return timedOut(ref) || size != null && size.oversized();
    }

    String warning(String ref) {
        if (timedOut(ref)) return "Log was not read to the end because the time limit expired.";
        return truncated(ref) ? "Log was not read to the end because of the size limit (" + ask.logKib() + " KiB)." : "";
    }

    String render(String ref, String message, List<String> contributors) {
        String warning = warning(ref);
        if (!contributors.isEmpty())
            return (warning.isEmpty() ? "" : warning + "\n") + String.join("\n", contributors);
        return warning.isEmpty() ? message : message + "\n" + warning;
    }

    CheckRead<CheckLogScan.Result> submit(CheckRun job, CheckReadTasks tasks, long deadline) {
        String ref = job.logRef();
        CheckLogProgress progress = new CheckLogProgress(ask, deadline);
        progressByRef.put(ref, progress);
        CheckLogStream.Request request = new CheckLogStream.Request(ask.repo(), job, ask.logKib() * 1024);
        return tasks.submit(new CheckRead.Name("log", ref),
                () -> capture(ref, progress.publish(source.streamCheckLog(request, progress::start))),
                new CheckRead.Recovery<>(null, () -> capture(ref, progress.timeout())));
    }

    void verify(String ref, RelatedCheckFacts files) throws InterruptedException {
        progressByRef.get(ref).verify(files);
    }

    private CheckLogScan.Result capture(String ref, CheckLogStream.Result<CheckLogScan.Result> result) {
        if (result.stop() == Stop.TIME) timeouts.add(ref);
        else if (result.stop() == Stop.EOF || result.stop() == Stop.SIZE) sizes.put(ref, CheckLogNotice.Size.of(result));
        else return null;
        return result.value();
    }

    CheckLogNotice notice(int expected) {
        CheckLogNotice notice = CheckLogNotice.of(ask.head(), ask.logKib(), List.copyOf(sizes.values()));
        if (notice == null || notice.oversized() == 0 && notice.logs() != expected) return null;
        return notice;
    }
}
