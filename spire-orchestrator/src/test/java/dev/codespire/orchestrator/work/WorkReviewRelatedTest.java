package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Body;
import dev.codespire.contract.scm.RepoRef;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;

class WorkReviewRelatedTest {
    private static final FailedCheck SUMMARY = annotated("build", "summary", "summary-run");

    static class Required extends Fake {
        final ConcurrentLinkedQueue<String> calls = new ConcurrentLinkedQueue<>();

        List<String> paths = List.of("src/test/WorkGateChannelsIT.java", "Example.java");

        @Override public List<String> fetchDiagnosticPaths(RepoRef repo, String commit) {
            assertEquals(REPO, repo);
            assertEquals(HEAD, commit);
            return paths;
        }

        Required() {
            scope = CheckScope.REQUIRED;
            held = List.of(SUMMARY);
            logBody = new Body("WorkGateChannelsIT > example FAILED\nAssertionError: TEST-value" + FAILED_STEP, 811_008L);
        }

        @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
            calls.add("log-" + job.logRef());
            if (job.logRef().startsWith("summary")) return new Body("Process completed with exit code 1", 42L);
            return super.body(repo, job, bytes);
        }

        @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String ref) {
            calls.add("annotation-" + ref);
            if (ref.startsWith("summary")) return List.of();
            return super.fetchCheckAnnotations(repo, ref);
        }
    }

    @Test void fallbackIsPerCountedFailureAndEachContributorsNameIsVerifiedSeparately() {
        Required source = new Required();
        source.held = List.of(SUMMARY, annotated("other", "2", "22"), annotated("legacy", null, "33"));
        source.annotations = List.of(new CheckAnnotation("Example.java", 7));
        String longName = "z".repeat(161);
        source.files = List.of("jobs: build other legacy test-1 lint ``` all " + longName);
        source.related = new RelatedFailures(List.of(
                new RelatedJob("test-1 (computed)", "2", "22", false),
                new RelatedJob("lint ``` all", "3", "33", false),
                new RelatedJob(longName, "4", "44", false),
                new RelatedJob("token=TEST-private\n````", "denied", "55", false)), true);
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(READY, result.outcome());
        assertEquals(Set.of(SUMMARY), source.discoveries);
        assertEquals(3, result.targets().size());
        assertTrue(result.targets().stream().allMatch(WorkReviewFixPrompt.Target::blocking));
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 4, 3, 811_008L), result.logs());
        assertEquals(10, source.calls.size());
        assertEquals(10, Set.copyOf(source.calls).size());
        String message = result.targets().getFirst().message();
        assertTrue(message.contains("Failed job in the same run: test-1\nWorkGateChannelsIT FAILED"));
        assertTrue(message.contains(CheckDiagnostics.UNNAMED + "\nWorkGateChannelsIT FAILED"));
        assertTrue(message.contains(CheckDiagnostics.UNNAMED + "\nExample.java:7 error"));
        String prompt = WorkReviewFixPrompt.checks(result.targets());
        assertTrue(prompt.contains("\n````\n"));
        for (String hidden : List.of("computed", "example FAILED", "TEST-value", "TEST-private", longName, "T4 [blocking"))
            assertFalse(prompt.contains(hidden));
    }

    @Test void relatedFactsRequireTrackedIdentifiersEvenWhenTheyLookLikeCode() {
        Required source = new Required();
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", false)), true);
        source.annotations = List.of(new CheckAnnotation("src/Credential.java", 42));
        source.logBody = new Body("CredentialTest FAILED\nsrc/Credential.java:7 error");
        assertEquals(UNLOCATED, source.read().outcome());
        source.logBody = new Body("CredentialTest FAILED\nExample.java:3 error CredentialException\n"
                + "Credential.WorkGateChannelsIT > Credential FAILED");
        String message = source.read().targets().getFirst().message();
        assertTrue(message.contains("WorkGateChannelsIT FAILED"));
        assertTrue(message.contains("Example.java:3 error"));
        assertFalse(message.contains("Credential"));
        source.paths = null;
        assertEquals(INSUFFICIENT, source.read().outcome());
    }

    @Test void incompleteDiscoveryInAllScopeIsNotAnEmptyProof() {
        Required source = new Required();
        source.scope = CheckScope.ALL;
        source.held = List.of(SUMMARY, annotated("other", "summary2", "summary-run2"));
        assertEquals(UNLOCATED, source.read().outcome());
        source.related = RelatedFailures.INCOMPLETE;
        assertEquals(INSUFFICIENT, source.read().outcome());
    }

    @Test void failedAnnotationsDoNotHideACompleteSizeMeasurement() {
        Required source = new Required();
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "denied", false)), true);
        source.logBody = new Body("exit code 1", 11L);
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(INSUFFICIENT, result.outcome());
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 2, 0, null), result.logs());
    }

    @Test void dependenciesTakePriorityAndRepeatedHandlesEvenFailuresAreReadOnce() {
        Required source = new Required();
        source.held = List.of(SUMMARY, SUMMARY, annotated("other", "summary2", "summary-run"));
        RelatedJob cause = new RelatedJob("test-1", "2", "denied", true);
        source.related = new RelatedFailures(List.of(cause, cause, new RelatedJob("other", "foreign", "foreign", false)), true);
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(3, result.targets().size());
        assertEquals(List.of("check:1", "check:2", "check:3"), result.targets().stream().map(WorkReviewFixPrompt.Target::key).toList());
        for (WorkReviewFixPrompt.Target target : result.targets()) assertEquals("Failed dependency: test-1\nWorkGateChannelsIT FAILED\n" + WARNING, target.message());
        assertEquals(5, source.calls.size());
        assertEquals(Set.of("log-summary", "log-summary2", "annotation-summary-run", "log-2", "annotation-denied"),
                Set.copyOf(source.calls));
        assertEquals(3, result.logs().logs());
    }

    @Test void allChecksOmitOnlyTheCoveredSummaryBeforeNumbering() {
        Required source = new Required() {
            @Override public RelatedFailures fetchRelatedFailures(RepoRef repo, String head, FailedCheck check) {
                discoveries.add(check);
                return check.equals(SUMMARY) ? related : RelatedFailures.NONE;
            }
        };
        source.scope = CheckScope.ALL;
        FailedCheck independent = annotated("legacy", "summary2", "summary-independent");
        source.held = List.of(annotated("test-1", "3", "33"), SUMMARY, independent, annotated("other", "2", "22"));
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", true),
                new RelatedJob("test-1", "3", "33", true), new RelatedJob("legacy", "summary2", "summary-independent", false)), true);
        WorkReviewChecks.Evidence result = source.read();
        assertEquals(READY, result.outcome());
        assertEquals(List.of("check:1", "check:2", "check:3"), result.targets().stream().map(WorkReviewFixPrompt.Target::key).toList());
        assertEquals(CheckDiagnostics.UNAVAILABLE, result.targets().getFirst().message());
        assertEquals(Set.of(SUMMARY, independent), source.discoveries);
        assertEquals(8, source.calls.size());
        assertEquals(8, Set.copyOf(source.calls).size());
        String prompt = WorkReviewFixPrompt.checks(result.targets());
        assertFalse(prompt.contains("T4 [blocking check]"));
        assertFalse(prompt.contains("\nbuild\n"));
        assertTrue(prompt.contains("T3 [blocking check]"));
        assertTrue(prompt.contains("test-1\nWorkGateChannelsIT FAILED"));
    }

    @Test void incompleteOrUncountedOrFactlessCausesNeverRemoveTheSummary() {
        RelatedJob one = new RelatedJob("other", "2", "22", true);
        for (RelatedFailures proof : List.of(new RelatedFailures(List.of(one), false),
                new RelatedFailures(List.of(new RelatedJob("other", "2", "22", false)), true),
                new RelatedFailures(List.of(one, new RelatedJob("other", "2", "wrong", true)), true),
                new RelatedFailures(List.of(one, new RelatedJob("legacy", "summary2", "summary-run2", true)), true))) {
            Required source = new Required();
            source.scope = CheckScope.ALL;
            source.held = List.of(SUMMARY, annotated("other", "2", "22"), annotated("legacy", "summary2", "summary-run2"));
            source.related = proof;
            assertEquals(3, source.read().targets().size());
            assertEquals(6, source.calls.size());
        }
    }

    @Test void unknownScopeNeverAuthorizesGroupingOrExpansion() {
        Required source = new Required();
        source.scope = null;
        source.held = List.of(SUMMARY, annotated("other", "2", "22"));
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", true)), true);
        assertEquals(2, source.read().targets().size());
        assertTrue(source.discoveries.isEmpty());
    }

    @Test void allChecksRetainSummariesWithTheirOwnFactsOrAnIncompleteRead() {
        for (Body own : List.of(new Body("ExampleTest FAILED"), Body.cut("exit"),
                new Body("exit", 811_008L))) {
            Required source = new Required() {
                @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                    return job.logRef().equals("summary") ? own : super.body(repo, job, bytes);
                }
            };
            source.scope = CheckScope.ALL;
            source.held = List.of(SUMMARY, annotated("other", "2", "22"));
            source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", true)), true);
            assertEquals(2, source.read().targets().size());
            assertTrue(source.discoveries.isEmpty());
        }
    }

    @Test void completeGenericEvidenceDiffersFromFailedDiscoveryOrSiblingReads() {
        Required source = new Required();
        source.scope = CheckScope.ALL;
        assertEquals(UNLOCATED, source.read().outcome());
        assertTrue(source.discoveries.isEmpty());
        source.scope = CheckScope.REQUIRED;
        assertEquals(UNLOCATED, source.read().outcome());
        source.related = RelatedFailures.INCOMPLETE;
        WorkReviewChecks.Evidence partial = source.read();
        assertEquals(INSUFFICIENT, partial.outcome());
        assertNull(partial.logs());
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", false)), true);
        source.logBody = new Body("exit code 1");
        assertEquals(UNLOCATED, source.read().outcome());
        source.logBody = null;
        assertEquals(INSUFFICIENT, source.read().outcome());
        assertEquals(Set.of(SUMMARY), source.discoveries);
    }

    @Test void directJobsReserveCapacityBeforeExpansionAndOverflowNeverDropsABlocker() {
        for (int total : List.of(12, 13)) {
            Required source = new Required();
            source.held = List.of(SUMMARY, FAIL);
            source.related = new RelatedFailures(IntStream.range(2, total)
                    .mapToObj(i -> new RelatedJob("other", "" + i, "run-" + i, false)).toList(), true);
            WorkReviewChecks.Evidence result = source.read();
            assertEquals(total == 12 ? READY : INSUFFICIENT, result.outcome());
            assertEquals(total == 12 ? 2 : 0, result.targets().size());
            assertTrue(source.calls.contains("log-1"));
            assertEquals(12, result.logs().logs());
        }
    }

    @Test void stuckDiscoveryIsCancelledWithoutWaitingOrLosingAnotherBlocker() throws Exception {
        CountDownLatch cancelled = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Required source = new Required() {
            @Override public RelatedFailures fetchRelatedFailures(RepoRef repo, String head, FailedCheck check) {
                while (release.getCount() > 0) {
                    try { release.await(); }
                    catch (InterruptedException ignored) { cancelled.countDown(); }
                }
                return RelatedFailures.NONE;
            }
        };
        source.held = List.of(SUMMARY, FAIL);
        try {
            WorkReviewChecks.Evidence result = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> source.read(Duration.ofMillis(500)));
            assertEquals(READY, result.outcome());
            assertEquals(2, result.targets().size());
            assertEquals(CheckDiagnostics.UNAVAILABLE, result.targets().getFirst().message());
            assertEquals(811_008L, result.logs().largestBytes());
            assertTrue(cancelled.await(1, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }

    @Test void aTimedOutSiblingAnnotationKeepsTheMeasuredOversizedLog() {
        Required source = new Required() {
            @Override public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String ref) {
                if (!"slow".equals(ref)) return super.fetchCheckAnnotations(repo, ref);
                try { Thread.sleep(30_000); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                return List.of();
            }
        };
        source.logBody = new Body("partial\nexit code 1", 811_008L);
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "slow", false)), true);
        WorkReviewChecks.Evidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(3),
                () -> source.read(Duration.ofMillis(500)));
        assertEquals(INSUFFICIENT, evidence.outcome());
        assertEquals(new CheckLogNotice(HEAD, LOG_KIB, 2, 1, 811_008L), evidence.logs());
        source.logBody = new Body("WorkGateChannelsIT FAILED");
        WorkReviewChecks.Evidence located = assertTimeoutPreemptively(Duration.ofSeconds(3),
                () -> source.read(Duration.ofMillis(500)));
        assertEquals(READY, located.outcome());
        assertTrue(located.targets().getFirst().message().contains("WorkGateChannelsIT FAILED"));
    }

    @Test void repeatedContributorsCanExceedTheRenderedLimitEvenWithinTheJobBudget() {
        Required source = new Required();
        source.held = List.of(SUMMARY, annotated("other", "summary2", "second"));
        String file = "src/" + "dir/".repeat(50) + "Main.java";
        source.paths = List.of(file);
        source.logBody = new Body(IntStream.rangeClosed(1, 4).mapToObj(line -> file + ":" + line + ": error")
                .collect(java.util.stream.Collectors.joining("\n")));
        source.related = new RelatedFailures(IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new RelatedJob("test-1", "" + i, "run-" + i, false)).toList(), true);
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(INSUFFICIENT, evidence.outcome());
        assertTrue(evidence.targets().isEmpty());
        assertEquals(12, evidence.logs().logs());
        source.held = List.of(SUMMARY);
        assertEquals(READY, source.read().outcome());
    }

    @Test void aRelatedSizeWarningSurvivesBesideAnotherBlockerButCannotLocateTheRepair() {
        Required source = new Required() {
            @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                if (job.logRef().equals("1")) return new Body("LocatedTest FAILED");
                return super.body(repo, job, bytes);
            }
        };
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "2", "22", true)), true);
        source.logBody = Body.cut("WorkGateChannelsIT FAILED\n");
        assertEquals(UNLOCATED, source.read().outcome());
        source.held = List.of(SUMMARY, annotated("other", "1", "11"));
        var evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(2, evidence.targets().size());
        assertFalse(WorkReviewFixPrompt.hasEvidence(evidence.targets().getFirst()));
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("Failed dependency: test-1\n" + CheckDiagnostics.UNAVAILABLE + "\n" + WARNING));
        assertTrue(prompt.contains("LocatedTest FAILED"));
        assertFalse(prompt.contains("WorkGateChannelsIT"));
    }
}
