package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.k8s.KindRuntime;
import dev.codespire.runtime.k8s.KubernetesRunRuntime;
import dev.codespire.runtime.k8s.PublisherPods;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One work item and two run workers on one run namespace and one real database (artyomsv/code-spire#679). Each worker has the
 * real consumers, stores, launcher and arm. The broker is not here: the test hands out the commands, and only the agent is a
 * script.
 */
@Tag("kind")
class TwoWorkersJourneyOnKindIT extends BuildStoreKindCase {
    private static final UUID DELIVERY = UUID.fromString("00000000-0000-4000-8000-000000000679");
    private static final int PERMIT_SECONDS = 300;
    private static final int LIMIT_MINUTES = 5;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final CountDownLatch isBack = new CountDownLatch(1);
    private PostgresByHand tables;
    private PublisherPods publishers;
    private Worker first;
    private Worker second;

    @BeforeEach
    void twoWorkers() {
        tables = PostgresByHand.start();
        publishers = KindRuntime.watchPublishers(namespace);
        first = new Worker(arm);
        second = new Worker(anotherArm());
    }

    @AfterEach
    void stopThem() {
        isBack.countDown();
        threads.shutdownNow();
        if (publishers != null) {
            publishers.close();
        }
        if (tables != null) {
            tables.close();
        }
    }

    @Test
    void twoWorkersTakeOneItemToItsBranch() throws Exception {
        RunCommand.ExecuteWorkRun build = command(RUN).withStore(null);
        first.build(build, adds("TEST-new.txt"));
        RunCommand.VerifyWork failing = second.check(build, "test -f TEST-next.txt");
        assertEquals(WorkVerification.Outcome.FAILED, second.checked.get(failing.attemptId()).outcome());

        RunCommand.ExecuteWorkRun next = command(NEXT).withStore(null);
        RunCommand.ExecuteWorkRun retry = next.withExecution(next.execution().fromCheckpoint(RUN, readyOf(build).head()));
        first.build(retry, "test -f /workspace/TEST-new.txt && { " + adds("TEST-next.txt") + "; }");
        RunCommand.VerifyWork passing = second.check(retry, "test -f TEST-new.txt && test -f TEST-next.txt");
        assertEquals(WorkVerification.Outcome.PASSED, second.checked.get(passing.attemptId()).outcome());
        for (RunCommand.VerifyWork check : List.of(failing, passing)) {
            assertEquals(second.id(), ownerOf(check), "the build was made by the other worker");
        }

        bothGet(permitOf(retry));

        assertEquals(1, first.publications.size() + second.publications.size(), "only one worker may take the permit");
        assertPublishedOnce(retry);
        assertTrue(origin.filesOf(BRANCH).containsAll(List.of("TEST-new.txt", "TEST-next.txt")));
    }

    /** The first one is dead in the worst moment: its publisher has pushed, and nothing of that is in the database. */
    @Test
    void aWorkerEndsThePublicationOfADeadOne() throws Exception {
        RunCommand.ExecuteWorkRun build = command(RUN).withStore(null);
        first.build(build, adds("TEST-new.txt"));
        CountDownLatch isPushed = new CountDownLatch(1);
        first.afterPublication = () -> {
            isPushed.countDown();
            awaitQuietly(isBack);
        };
        Future<?> dead = threads.submit(() -> first.builds.publish(permitOf(build)));
        assertTrue(isPushed.await(LIMIT_MINUTES, TimeUnit.MINUTES), "the first worker has published");

        second.builds.recover();
        assertEquals(List.of(), second.publications, "its owner still gives a sign of life");

        tables.change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 days' WHERE run_id=?", RUN);
        second.builds.recover();
        assertEquals(List.of(second.id()), second.publications, "the owner of the lease while the second one publishes");
        assertPublishedOnce(build);

        isBack.countDown();
        dead.get(LIMIT_MINUTES, TimeUnit.MINUTES);
        assertPublishedOnce(build);
    }

    private void bothGet(RunCommand.PublishWorkRun permit) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<Future<?>> both = new ArrayList<>();
        for (Worker worker : List.of(first, second)) {
            both.add(threads.submit(() -> {
                start.await(30, TimeUnit.SECONDS);
                worker.builds.publish(permit);
                return null;
            }));
        }
        for (Future<?> one : both) {
            one.get(LIMIT_MINUTES, TimeUnit.MINUTES);
        }
    }

    private void assertPublishedOnce(RunCommand.ExecuteWorkRun build) throws InterruptedException {
        RunResult.RunFinished end = assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals("refs/heads/" + BRANCH, end.pushedRef());
        assertEquals(readyOf(build).head(), origin.commitOf(BRANCH));
        assertEquals(1, publishers.uids().size(), "one publisher pod, and never a second one");
        // Each worker sends every stored end, so both may have sent this one.
        assertEquals(List.of(end), Stream.concat(first.reported.stream(), second.reported.stream())
                .filter(RunResult.RunFinished.class::isInstance).distinct().toList());
        assertTrue(arm.discoverUnits().stream().noneMatch(unit -> unit.runId().equals(build.runId())), "the unit is released");
    }

    private WorkRunStore.Held rowOf(RunCommand.ExecuteWorkRun build) {
        return second.stores.runs.find(build.runId()).orElseThrow();
    }

    private RunResult.RunWorkReady readyOf(RunCommand.ExecuteWorkRun build) {
        WorkRunStore.Held row = rowOf(build);
        return assertInstanceOf(RunResult.RunWorkReady.class, row.ready(), String.valueOf(row.terminal()));
    }

    private String ownerOf(RunCommand.VerifyWork check) throws SQLException {
        return tables.text("SELECT owner_id FROM runworker.work_verify WHERE attempt_id=?", check.attemptId());
    }

    private RunCommand.PublishWorkRun permitOf(RunCommand.ExecuteWorkRun build) {
        Instant now = Instant.now();
        return new RunCommand.PublishWorkRun(build.runId(), new WorkPublicationPermit(build.work(), DELIVERY,
                readyOf(build).head(), now.minusSeconds(1), now.plusSeconds(PERMIT_SECONDS), List.of()), scm(build.runId()));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(LIMIT_MINUTES, TimeUnit.MINUTES);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** One run worker, wired as the application wires its own. */
    private final class Worker {
        final WorkRunWorker builds = new WorkRunWorker();
        final WorkVerifyWorker checks = new WorkVerifyWorker();
        /** The owner of the build's lease, at each call of the arm for its publisher. */
        final List<String> publications = new CopyOnWriteArrayList<>();
        final List<RunResult> reported = new CopyOnWriteArrayList<>();
        final Map<UUID, WorkVerification> checked = new ConcurrentHashMap<>();
        final StoresByHand stores;
        private final PublicationRuntime runtime;
        /** Runs when the arm has published, before this worker knows it. */
        volatile Runnable afterPublication = () -> { };

        Worker(KubernetesRunRuntime own) {
            runtime = (PublicationRuntime) Proxy.newProxyInstance(Worker.class.getClassLoader(),
                    new Class<?>[] {PublicationRuntime.class}, (proxy, method, arguments) -> answer(own, method, arguments));
            // As the application's own: a stored unit may have a property that its record does not take back.
            ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            stores = new StoresByHand(new StoresByHand.Tables(tables.source(), mapper, fixture.encryption), runtime,
                    new HeldBuildUsers());
            wireTheBuilds();
            wireTheChecks();
            stores.wire(builds, checks);
        }

        private Object answer(KubernetesRunRuntime own, Method method, Object[] arguments) throws Throwable {
            boolean isPublication = method.getName().equals("publishHeld");
            if (isPublication) {
                publications.add(stores.leases.find(((RunHandle) arguments[0]).runId()).orElseThrow().ownerId());
            }
            try {
                Object result = method.invoke(own, arguments);
                if (isPublication) {
                    afterPublication.run();
                }
                return result;
            } catch (InvocationTargetException failed) {
                throw failed.getCause();
            }
        }

        private void wireTheBuilds() {
            builds.hand = new WorkInHand();
            builds.registry = new RunRegistry();
            builds.runtime = runtime;
            builds.stored = new FakeStoredBuilds();
            builds.reads = new FakeStoredReads();
            builds.successors = successors();
            builds.successors.reads = builds.reads;
            builds.failures = new FakeRunFailures();
            builds.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
            builds.transcript = new RunTranscript() {
                @Override public void emit(RunEventRecord event, BiConsumer<Void, Throwable> onComplete) {
                    onComplete.accept(null, null);
                }
            };
            builds.results = new RunResultReporter() {
                @Override public boolean report(RunResult result) {
                    return reported.add(result);
                }

                @Override public void post(RunResult result) {
                    report(result);
                }
            };
        }

        private void wireTheChecks() {
            checks.hand = builds.hand;
            checks.registry = builds.registry;
            checks.runtime = runtime;
            checks.stored = builds.stored;
            checks.successors = builds.successors;
            checks.failures = builds.failures;
            checks.buildLane = BuildLaneTest.lane("on");
            checks.reporter = new RunVerificationReporter() {
                @Override public boolean report(RunVerification result) {
                    if (result instanceof RunVerification.RunWorkVerified verified) {
                        checked.put(verified.verification().attemptId(), verified.verification());
                    }
                    return true;
                }
            };
        }

        String id() {
            return stores.leases.ownerId();
        }

        void build(RunCommand.ExecuteWorkRun build, String script) {
            builds.launcher = launcherOn(runtime, script);
            try {
                builds.execute(Message.of((RunCommand) build), build).toCompletableFuture().join();
            } finally {
                builds.launcher.stopStreams();
            }
            readyOf(build);
        }

        /** A check of this build with one command, whichever worker built it. */
        RunCommand.VerifyWork check(RunCommand.ExecuteWorkRun build, String line) {
            RunCommand.VerifyWork check = new RunCommand.VerifyWork(build.runId(), build.work(), UUID.randomUUID(),
                    readyOf(build).head(), List.of(line), PERMIT_SECONDS);
            checks.execute(Message.of((RunCommand) check), check).toCompletableFuture().join();
            return check;
        }
    }
}
