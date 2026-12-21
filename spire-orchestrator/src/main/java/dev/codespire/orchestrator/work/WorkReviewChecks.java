package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.secrets.SecretScrub;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Read before taking the decision locks. The caller must revalidate the observed item and skipped run. */
@ApplicationScoped
public class WorkReviewChecks {
    static final int MAX_JOBS = 12;
    static final int MAX_SECTION = 18_000;
    enum Outcome { READY, PENDING, SUPERSEDED, INSUFFICIENT }
    record Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets) {
        Evidence(Outcome outcome) { this(outcome, List.of()); }
    }

    @Inject WorkSourceRegistry sources;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;

    Evidence read(WorkItemEvent item) {
        try {
            var source = sources.get(item.sourceId()).orElseThrow();
            if (!item.repositoryId().equals(source.repositoryId())) return new Evidence(Outcome.INSUFFICIENT);
            var reviewer = accounts.resolve(item.repositoryId(), ProviderRole.REVIEWER).orElseThrow();
            var scrub = SecretScrub.of(List.of(new SecretScrub.Credential(reviewer.authUsername(), reviewer.secret())));
            return read(clients.diffSource(reviewer).requiringCompleteChecks(), source.repository(), item.progress().execution().head(), scrub,
                    Duration.ofSeconds(20));
        } catch (RuntimeException unavailable) {
            return new Evidence(Outcome.INSUFFICIENT);
        }
    }

    static Evidence read(DiffSource source, RepoRef repo, String head, SecretScrub scrub, Duration budget) {
        long deadline = System.nanoTime() + budget.toNanos();
        var reads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            // The two permissions are independent. A slow endpoint cannot prevent the other read from starting.
            long metadataDeadline = deadline - budget.toNanos() / 2;
            var runs = reads.submit(() -> source.fetchCheckRuns(repo, head));
            var statuses = reads.submit(() -> source.fetchCommitStatuses(repo, head));
            Map<String, CheckRun> latest = new TreeMap<>();
            boolean complete = collect(latest, "job:", await(runs, metadataDeadline));
            complete &= collect(latest, "status:", await(statuses, metadataDeadline));
            if (!complete || latest.isEmpty()) return new Evidence(Outcome.INSUFFICIENT);
            List<CheckRun> failed = latest.values().stream().filter(CheckRun::failed).toList();
            if (failed.isEmpty()) {
                boolean pending = latest.values().stream().anyMatch(run -> switch (run.conclusion()) {
                    case "pending", "queued", "in_progress", "waiting", "requested" -> true;
                    default -> false;
                });
                return new Evidence(pending ? Outcome.PENDING : Outcome.SUPERSEDED);
            }
            if (failed.size() > MAX_JOBS) return new Evidence(Outcome.INSUFFICIENT);
            List<Future<String>> messages = new ArrayList<>();
            for (CheckRun job : failed) {
                messages.add(reads.submit(() -> job.logRef() == null || job.logRef().isBlank()
                        ? CheckDiagnostics.UNAVAILABLE
                        : CheckDiagnostics.message(scrub, source.fetchCheckLogTail(repo, job, CheckDiagnostics.TAIL_BYTES))));
            }
            List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
            boolean actionable = false;
            for (int i = 0; i < failed.size(); i++) {
                String name = CheckDiagnostics.clean(scrub, failed.get(i).name());
                if (name.isBlank() || name.length() > 160) return new Evidence(Outcome.INSUFFICIENT);
                String message = await(messages.get(i), deadline);
                if (message == null) message = CheckDiagnostics.UNAVAILABLE;
                actionable |= !CheckDiagnostics.UNAVAILABLE.equals(message);
                targets.add(new WorkReviewFixPrompt.Target(i + 1, "check:" + (i + 1), "BLOCKER", name, message, null, true));
            }
            if (!actionable || WorkReviewFixPrompt.checks(targets).length() > MAX_SECTION)
                return new Evidence(Outcome.INSUFFICIENT);
            return new Evidence(Outcome.READY, List.copyOf(targets));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Evidence(Outcome.INSUFFICIENT);
        } finally {
            // close() would wait past the deadline for an adapter ignoring interruption.
            reads.shutdownNow();
        }
    }

    /** Newest first within each source. A green or running rerun masks the previous failure. */
    private static boolean collect(Map<String, CheckRun> latest, String prefix, List<CheckRun> jobs) {
        if (jobs == null || jobs.size() > 300) return false;
        for (CheckRun job : jobs) {
            if (job == null || job.name() == null || job.name().isBlank() || job.name().length() > 512
                    || job.conclusion() == null || job.conclusion().isBlank()) return false;
            latest.putIfAbsent(prefix + job.name(), job);
        }
        return true;
    }

    private static <T> T await(Future<T> read, long deadline) throws InterruptedException {
        try {
            return read.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException | TimeoutException unavailable) {
            read.cancel(true);
            return null;
        }
    }
}
