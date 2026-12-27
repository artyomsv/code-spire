package dev.codespire.runworker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A {@link RunDispatcher} wired to {@link RunDispatcherTest}'s fakes, shared by the dispatcher's test classes. The
 * claims, the launch and the lease record their calls in one {@link #order}.
 */
final class DispatcherFixture {

    final List<String> order = new ArrayList<>();

    final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(order);

    final RunDispatcherTest.FakeLauncher launcher = new RunDispatcherTest.FakeLauncher(order);

    final RunDispatcherTest.FakeRuntime runtime = new RunDispatcherTest.FakeRuntime();

    final RunDispatcherTest.FakeEmitter results = new RunDispatcherTest.FakeEmitter();

    final RunDispatcherTest.FakeLeases leases = new RunDispatcherTest.FakeLeases(order);

    final RunRegistry registry = new RunRegistry();

    /** The build lane's work at each status, as the orchestrator would be told. */
    final List<List<String>> listed = new ArrayList<>();

    /** What was in {@link #order} at each status. */
    final List<List<String>> doneBeforeEach = new ArrayList<>();

    final RunDispatcher dispatcher = dispatcher();

    static OwedResults owedTo(WorkInHand hand, RunDispatcherTest.FakeEmitter broker) {
        OwedResults owed = new OwedResults();
        owed.hand = hand;
        owed.results = broker;
        owed.resultAckSeconds = 1;
        return owed;
    }

    /** The parameter must not have the name of the reporter's own field, which would hide it. */
    private RunWorkerStatusReporter statusOf(BuildLaneWork work) {
        return new RunWorkerStatusReporter() {
            @Override
            public synchronized void report() {
                listed.add(work.ids());
                doneBeforeEach.add(List.copyOf(order));
            }
        };
    }

    private RunDispatcher dispatcher() {
        RunDispatcher d = new RunDispatcher();
        d.hand = new WorkInHand();
        d.elsewhere = new NothingElsewhere();
        d.laneWork = new BuildLaneWork();
        d.status = statusOf(d.laneWork);
        d.owed = owedTo(d.hand, results);
        d.claims = claims;
        d.runtime = runtime;
        d.launcher = launcher;
        d.results = results;
        d.leases = leases;
        d.registry = registry;
        // The real collaborator with a faked credential source, so the dispatcher's own failures
        // get the same scrub and the same retry answer the launcher's do. Leaving it unwired is
        // what the review found: this class built details the launcher's rules never touched.
        d.failures = RunLauncherTest.failuresWith(new Credentials() {
            @Override
            public Scm scm(String runId, String packed) {
                return new Scm(RunLauncherTest.SCM_USERNAME, RunLauncherTest.READ_SECRET,
                        RunLauncherTest.SCM_USERNAME, RunLauncherTest.WRITE_SECRET);
            }

            @Override
            public Map<String, String> harnessEnv(String runId, String packed) {
                return Map.of("OPENAI_API_KEY", RunLauncherTest.MODEL_KEY);
            }
        });
        return d;
    }
}
