package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.impl.VertxInternal;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A real Vert.x whose process-wide limit is short: which busy threads does its checker name? */
class RunSlotPoolsTest {

    private static final long PROCESS_LIMIT_MS = 100;

    private static final long CHECK_EVERY_MS = 20;

    private static final long RELEASE_WAIT_SECONDS = 30;

    /** For a pool to start its task, for a warning to come, and for Vert.x to close. */
    private static final long EVENT_WAIT_SECONDS = 10;

    private static final String ANOTHER_POOL = "TEST-another-pool";

    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    private final CountDownLatch release = new CountDownLatch(1);

    private Vertx vertx;

    /** Referred to for the whole test, as the bean does. */
    private WorkerExecutor made;

    @BeforeEach
    void start() {
        vertx = Vertx.vertx(new VertxOptions()
                .setBlockedThreadCheckInterval(CHECK_EVERY_MS).setBlockedThreadCheckIntervalUnit(TimeUnit.MILLISECONDS)
                .setMaxWorkerExecuteTime(PROCESS_LIMIT_MS).setMaxWorkerExecuteTimeUnit(TimeUnit.MILLISECONDS)
                .setMaxEventLoopExecuteTime(PROCESS_LIMIT_MS).setMaxEventLoopExecuteTimeUnit(TimeUnit.MILLISECONDS));
        ((VertxInternal) vertx).blockedThreadChecker()
                .setThreadBlockedHandler(blocked -> warned.add(blocked.thread().getName()));
    }

    @AfterEach
    void stop() throws Exception {
        release.countDown();
        vertx.close().toCompletionStage().toCompletableFuture().get(EVENT_WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /** As the messaging library asks for a pool: by name and size, with no limit of its own. */
    private WorkerExecutor asTheLibrary(String name) {
        return vertx.createSharedWorkerExecutor(name, 1);
    }

    private void occupy(WorkerExecutor pool) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        pool.executeBlocking(() -> holdUntilReleased(started), false);
        assertTrue(started.await(EVENT_WAIT_SECONDS, TimeUnit.SECONDS), "TEST the pool ran nothing");
    }

    private boolean holdUntilReleased(CountDownLatch started) throws InterruptedException {
        started.countDown();
        return release.await(RELEASE_WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private void awaitWarningOf(String thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(EVENT_WAIT_SECONDS);
        while (warned.stream().noneMatch(name -> name.startsWith(thread))) {
            assertTrue(System.nanoTime() < deadline, "no warning for " + thread + ", only " + warned);
            Thread.sleep(CHECK_EVERY_MS);
        }
    }

    /** The other threads start later and are warned about, so the run slot was already over the process's limit. */
    @Test
    void aBusyRunSlotIsSilentWhileAnotherPoolAndAnEventLoopAreNamed() throws Exception {
        made = RunSlotPools.make(vertx, new RunSlotPools.Pool(RunSlotPools.BUILDS, 1, Duration.ofMinutes(90))).orElseThrow();
        occupy(asTheLibrary(RunSlotPools.BUILDS));
        occupy(asTheLibrary(ANOTHER_POOL));
        vertx.runOnContext(ignored -> awaitRelease());

        awaitWarningOf(ANOTHER_POOL);
        awaitWarningOf("vert.x-eventloop");

        assertEquals(Set.of(), warnedOf(RunSlotPools.BUILDS));
    }

    @Test
    void aRunSlotThatIsBusyPastItsLanesLimitIsNamed() throws Exception {
        made = RunSlotPools.make(vertx, new RunSlotPools.Pool(RunSlotPools.BUILDS, 1, Duration.ofMillis(PROCESS_LIMIT_MS)))
                .orElseThrow();
        occupy(asTheLibrary(RunSlotPools.BUILDS));

        awaitWarningOf(RunSlotPools.BUILDS);
    }

    /** Vert.x would refuse it and stop the start; the library then says what is wrong, as before. */
    @Test
    void aPoolWithNoSlotIsLeftToTheLibrary() {
        assertEquals(Optional.empty(),
                RunSlotPools.make(vertx, new RunSlotPools.Pool(RunSlotPools.BUILDS, 0, Duration.ofMinutes(90))));
    }

    @Test
    void aPoolWithNoTimeIsLeftToTheLibrary() {
        assertEquals(Optional.empty(), RunSlotPools.make(vertx, new RunSlotPools.Pool(RunSlotPools.BUILDS, 1, Duration.ZERO)));
    }

    private Set<String> warnedOf(String pool) {
        return warned.stream().filter(name -> name.startsWith(pool)).collect(Collectors.toSet());
    }

    private void awaitRelease() {
        try {
            release.await(RELEASE_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
