package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.CheckDiagnostics.Diagnosis;
import dev.codespire.orchestrator.work.CheckDiagnostics.Log;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewChecks.Outcome;
import dev.codespire.secrets.SecretScrub;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/** Reads evidence only for counted failures, within one time budget. */
final class WorkReviewCheckRead {
    static final int MAX_JOBS = 12;
    static final int MAX_SECTION = 18_000;

    record Ask(RepoRef repo, String head, List<FailedCheck> failed, SecretScrub scrub, Duration budget, int logKib, CheckScope scope) {}

    private final DiffSource source;
    private final Ask ask;
    private final long deadline;
    private final ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor();
    private final CheckLogReads tails;
    private volatile boolean retryable;

    private WorkReviewCheckRead(DiffSource source, Ask ask) {
        this.source = source;
        this.ask = ask;
        this.tails = new CheckLogReads(source, ask);
        this.deadline = System.nanoTime() + ask.budget().toNanos();
    }

    static Evidence read(DiffSource source, Ask ask) {
        WorkReviewCheckRead read = new WorkReviewCheckRead(source, ask);
        try {
            List<FailedCheck> failed = ask.failed().stream().sorted(Comparator.comparing(FailedCheck::name)).toList();
            if (!WorkReviewChecks.readable(failed)) return new Evidence(Outcome.INSUFFICIENT);
            Evidence result = read.targets(failed);
            return read.retryable || read.deadline - System.nanoTime() <= 0 ? result.retryLater() : result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Evidence(Outcome.INSUFFICIENT).retryLater();
        } finally {
            // close() would wait past the deadline for an adapter ignoring interruption.
            read.reads.shutdownNow();
        }
    }

<<<<<<< HEAD
=======
    private Evidence evidence() throws InterruptedException {
        List<FailedCheck> failed = ask.failed().stream().sorted(Comparator.comparing(FailedCheck::name)).toList();
        boolean readable = !failed.isEmpty() && failed.size() < dev.codespire.contract.port.PullRequestLander.MAX_FAILED_CHECKS
                && failed.stream().allMatch(WorkReviewCheckRead::readable);
        return readable ? targets(failed) : new Evidence(Outcome.INSUFFICIENT);
    }

    private static boolean readable(FailedCheck check) {
        return (check.commitStatus() || !check.name().isBlank()) && !check.conclusion().isBlank() && !"completed".equals(check.conclusion());
    }

>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
    private record Identity(String log, String annotation) {
        boolean absent() { return log == null && annotation == null; }
        String handle() { return log == null ? annotation : log; }
    }
    private record Job(String name, Identity id, boolean dependency) {}
    private record Diagnostics(CheckRead<Log> log, CheckRead<List<String>> annotations) {}

    private final Map<String, CheckRead<String>> logs = new HashMap<>();
    private final Map<String, CheckRead<List<String>>> annotations = new HashMap<>();
    private final Set<Identity> jobs = new HashSet<>();
    private final View direct = new View();
    private final View related = new View();
    private final Map<Identity, CheckRead<List<Job>>> expansions = new HashMap<>();
    private int anonymous;
    private boolean overflow;
    private boolean complete = true;
    private boolean logsKnown = true;
    private CheckRead<RelatedCheckFacts> checkout;

    private static String handle(String value) { return value == null || value.isBlank() ? null : value; }

    private static Identity identity(FailedCheck check) {
        return new Identity(handle(check.logRef()), handle(check.runRef()));
    }

    private Evidence targets(List<FailedCheck> failed) throws InterruptedException {
        List<FailedCheck> directJobs = WorkReviewChecks.jobs(failed);
        // Reserve direct capacity before any discovery can schedule work.
        anonymous = failed.size() - directJobs.size();
        Set<Identity> reserved = new HashSet<>();
        for (FailedCheck check : directJobs) {
            Identity id = identity(check);
            if (id.absent()) anonymous++;
            else reserved.add(id);
        }
        if (reserved.size() + anonymous > MAX_JOBS) return new Evidence(Outcome.INSUFFICIENT);
        if (directJobs.isEmpty()) return render(failed, List.of());
        CheckRead<List<String>> files = submit(new CheckRead.Name("CI files", ask.head()),
                () -> source.fetchCiDefinitions(ask.repo(), ask.head()));
        for (FailedCheck check : directJobs) {
            Identity id = identity(check);
            if (!id.absent()) schedule(direct, id, new CheckRun(check.name(), check.conclusion(), id.log()));
        }
        if (ask.scope() == CheckScope.REQUIRED || ask.scope() == CheckScope.ALL && reserved.size() > 1) startDiscovery(directJobs);
        List<String> definitions = files.await(deadline - ask.budget().toNanos() / 2);
        return render(failed, definitions);
    }

    private Evidence render(List<FailedCheck> failed, List<String> definitions) throws InterruptedException {
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
        boolean located = false;
        for (FailedCheck check : failed) {
            if (check.commitStatus()) {
                targets.add(WorkReviewFixPrompt.status(targets.size() + 1, WorkReviewChecks.description(check, ask.scrub())));
                continue;
            }
            Identity id = identity(check);
            Diagnosis diagnosis = id.absent() ? Diagnosis.UNKNOWN : diagnose(id, check.conclusion());
            located |= diagnosis.cause() == CheckCause.CODE;
            String message = diagnosis.message();
            if (CheckDiagnostics.UNAVAILABLE.equals(message) && expansions.containsKey(id)) {
                List<Job> found = expansions.get(id).await(deadline);
                if (found == null) discoveryFailed();
                else if (ask.scope() == CheckScope.REQUIRED) {
                    List<String> clues = related(found, definitions);
                    located |= !clues.isEmpty();
                    if (!clues.isEmpty()) message = String.join("\n", clues);
                } else if ("failure".equals(check.conclusion()) && covered(found)) continue;
            }
            int number = targets.size() + 1;
            targets.add(new WorkReviewFixPrompt.Target(number, "check:" + number, "BLOCKER",
                    CheckDiagnostics.jobName(ask.scrub(), check.name(), definitions), message, null, true, diagnosis.cause()));
        }
        return result(targets, located ? Outcome.READY : Outcome.UNLOCATED);
    }

    private synchronized Evidence result(List<WorkReviewFixPrompt.Target> targets, Outcome outcome) {
        CheckLogNotice notice = tails.notice(logsKnown && !overflow ? logs.size() : -1);
        if (overflow) return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
        if (!complete && outcome == Outcome.UNLOCATED) outcome = Outcome.INSUFFICIENT;
        return Evidence.measured(outcome, targets, notice);
    }

    private void startDiscovery(List<FailedCheck> failed) {
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (ask.scope() == CheckScope.ALL && (id.log() == null || id.annotation() == null
                    || !"failure".equals(check.conclusion()))) continue;
            if (!id.absent()) expansions.computeIfAbsent(id, key -> submit(new CheckRead.Name("related jobs", key.handle()),
                    () -> expand(check, direct.entries.get(key))));
        }
    }

    private <T> CheckRead<T> submit(CheckRead.Name name, Callable<T> task) {
        return new CheckRead<>(name, reads.submit(inTime(task)), null);
    }

    private <T> Callable<T> inTime(Callable<T> task) {
        return () -> {
            if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
            T answer;
            try {
                answer = task.call();
            } catch (Exception failure) {
                if (WorkReviewChecks.transientFailure(failure)) retryable = true;
                throw failure;
            }
            if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
            return answer;
        };
    }

    /** A shared handle is fetched once. Direct and related uses can select different facts from the same tail. */
    private static final class View {
        private final Map<String, CheckRead<Log>> scans = new HashMap<>();
        private final Map<Identity, Diagnostics> entries = new ConcurrentHashMap<>();
    }

    private synchronized void schedule(View view, Identity id, CheckRun job) {
        if (view.entries.containsKey(id)) return;
        if (!jobs.contains(id) && jobs.size() + anonymous >= MAX_JOBS) {
            overflow = true;
            return;
        }
        jobs.add(id);
        if (view == related && checkout == null)
            checkout = submit(new CheckRead.Name("file list", ask.head()),
                    () -> RelatedCheckFacts.from(source.fetchDiagnosticPaths(ask.repo(), ask.head())));
        CheckRead<Log> log = id.log() == null ? CheckRead.answered(Log.EMPTY) : view.scans.computeIfAbsent(id.log(), ref -> scan(job, view));
        CheckRead<List<String>> places = id.annotation() == null ? EMPTY : annotations.computeIfAbsent(id.annotation(),
                ref -> submit(new CheckRead.Name("annotations", ref),
                        () -> CheckDiagnostics.places(ask.scrub(), source.fetchCheckAnnotations(ask.repo(), ref))));
        view.entries.put(id, new Diagnostics(log, places));
    }

    private CheckRead<Log> scan(CheckRun job, View view) {
        CheckRead<String> text = logs.computeIfAbsent(job.logRef(), ref -> submit(new CheckRead.Name("log", ref), () -> tails.lines(job)));
        Callable<Log> search = () -> {
            String lines = text.await(deadline);
            if (lines == null) return null;
            if (view == direct) return new CheckLogScan(ask.scrub(), lines).direct();
            RelatedCheckFacts files = checkout.await(deadline);
            if (files != null) return new Log(new CheckLogScan(ask.scrub(), lines, files::verify).facts(), Set.of());
            // No tree is needed to establish that a generic exit code names no place.
            return CheckDiagnostics.logFacts(ask.scrub(), lines).isEmpty() ? Log.EMPTY : null;
        };
        return new CheckRead<>(new CheckRead.Name("log search", job.logRef()), reads.submit(inTime(search)), text);
    }

    private static final CheckRead<List<String>> EMPTY = CheckRead.answered(List.of());

    /** Each direct job can start discovery as soon as both its handles answer, independently of slow peers. */
    private List<Job> expand(FailedCheck check, Diagnostics own) throws InterruptedException {
        if (!CheckDiagnostics.UNAVAILABLE.equals(diagnose(identity(check), check.conclusion()).message())) return List.of();
        if (ask.scope() == CheckScope.ALL && (tails.truncated(check.logRef())
                || own.log().await(deadline) == null || own.annotations().await(deadline) == null)) return List.of();
        if (deadline - System.nanoTime() <= 0) return null;
        DiffSource.RelatedFailures found = source.fetchRelatedFailures(ask.repo(), ask.head(), check);
        if (deadline - System.nanoTime() <= 0) return null;
        if (!found.complete()) discoveryFailed();
        if (ask.scope() == CheckScope.ALL) return causes(found);
        boolean dependencies = found.jobs().stream().anyMatch(DiffSource.RelatedJob::aggregated);
        Map<Identity, Job> unique = new LinkedHashMap<>();
        for (DiffSource.RelatedJob job : found.jobs()) {
            if (dependencies && !job.aggregated()) continue;
            Identity id = new Identity(handle(job.logRef()), handle(job.runRef()));
            if (id.absent()) {
                discoveryFailed();
                continue;
            }
            if (id.equals(identity(check))) continue;
            unique.putIfAbsent(id, new Job(job.name(), id, job.aggregated()));
            schedule(related, id, new CheckRun(job.name(), "failure", id.log()));
        }
        return List.copyOf(unique.values());
    }

    /** All-checks grouping can only reuse direct jobs. No sibling reads or recursive coverage. */
    private static List<Job> causes(DiffSource.RelatedFailures found) {
        if (!found.complete()) return List.of();
        return found.jobs().stream().filter(DiffSource.RelatedJob::aggregated)
                .map(job -> new Job(job.name(), new Identity(handle(job.logRef()), handle(job.runRef())), true)).toList();
    }

    private boolean covered(List<Job> causes) throws InterruptedException {
        if (causes == null || causes.isEmpty()) return false;
        for (Job cause : causes) {
            Identity id = cause.id();
            if (id.log() == null || id.annotation() == null
<<<<<<< HEAD
                    || ask.failed().stream().noneMatch(check -> "failure".equals(check.conclusion()) && identity(check).equals(id))
                    || diagnose(id, "failure").cause() == CheckCause.UNKNOWN) return false;
=======
                    || ask.failed().stream().noneMatch(check -> !check.commitStatus()
                            && "failure".equals(check.conclusion()) && identity(check).equals(id))
                    || CheckDiagnostics.UNAVAILABLE.equals(message(direct.entries.get(id)))) return false;
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
        }
        return true;
    }

    private synchronized void discoveryFailed() {
        if (ask.scope() == CheckScope.REQUIRED) logsKnown = false;
        incomplete();
    }

    private synchronized void incomplete() { complete = false; }

    private Diagnosis diagnose(Identity id, String conclusion) throws InterruptedException {
        Diagnostics read = direct.entries.get(id);
        Log log = read.log().await(deadline);
        List<String> places = read.annotations().await(deadline);
        if (log == null || places == null) incomplete();
        boolean reliable = id.log() != null && !tails.truncated(id.log()) && ask.failed().stream()
                .filter(check -> id.log().equals(check.logRef()) || id.annotation() != null && id.annotation().equals(check.runRef())).count() == 1;
        return CheckDiagnostics.diagnose(log, places, reliable ? conclusion : null);
    }

    private String relatedMessage(Diagnostics read) throws InterruptedException {
        Log log = read.log().await(deadline);
        List<String> places = read.annotations().await(deadline);
        if (places != null && !places.isEmpty()) {
            RelatedCheckFacts files = checkout.await(deadline);
            places = files == null ? null : files.verified(places);
        }
        if (log == null || places == null) incomplete();
        return CheckDiagnostics.message(log == null ? List.of() : log.facts(), places == null ? List.of() : places);
    }

    private List<String> related(List<Job> found, List<String> definitions) throws InterruptedException {
        List<String> facts = new ArrayList<>();
        for (Job job : found) {
            Diagnostics read = related.entries.get(job.id());
            if (read == null) continue;
            String message = relatedMessage(read);
            if (!CheckDiagnostics.UNAVAILABLE.equals(message)) {
                String label = job.dependency() ? "Failed dependency: " : "Failed job in the same run: ";
                facts.add(label + CheckDiagnostics.jobName(ask.scrub(), job.name(), definitions) + "\n" + message);
            }
        }
        return facts;
    }

<<<<<<< HEAD
    static boolean fits(List<WorkReviewFixPrompt.Target> targets) { return WorkReviewFixPrompt.checks(targets).length() <= MAX_SECTION; }
=======
    static boolean fits(List<WorkReviewFixPrompt.Target> targets) {
        return WorkReviewFixPrompt.checks(targets).length() <= MAX_SECTION;
    }

    private synchronized Evidence result(List<WorkReviewFixPrompt.Target> targets) {
        CheckLogNotice notice = tails.notice(logsKnown && !overflow ? logs.size() : -1);
        if (overflow || !fits(targets))
            return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
        if (targets.stream().noneMatch(WorkReviewFixPrompt::hasEvidence))
            return new Evidence(complete ? Outcome.UNLOCATED : Outcome.INSUFFICIENT, List.of(), notice);
        return new Evidence(Outcome.READY, List.copyOf(targets), notice);
    }
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
}
