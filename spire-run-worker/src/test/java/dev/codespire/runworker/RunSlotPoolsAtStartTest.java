package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.reactive.messaging.providers.connectors.WorkerPoolRegistry;
import io.vertx.core.impl.VertxThread;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

/** In the started worker, the pools the messaging library runs the two lanes on are the ones with the lanes' limits. */
@QuarkusTest
class RunSlotPoolsAtStartTest {

    /** For a free thread of the pool to answer; it has nothing to do with the limit under test. */
    private static final long ANSWER_WAIT_SECONDS = 30;

    @Inject
    WorkerPoolRegistry library;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.throttled.unprocessed-record-max-age.ms")
    long buildMaxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.throttled.unprocessed-record-max-age.ms")
    long reviewMaxAgeMs;

    @Test
    void eachLanesThreadMayBeBusyAsLongAsItsLaneAllows() throws Exception {
        assertEquals(Duration.ofMillis(buildMaxAgeMs), limitOf(RunSlotPools.BUILDS));
        assertEquals(Duration.ofMillis(reviewMaxAgeMs), limitOf(RunSlotPools.REVIEWS));
    }

    private Duration limitOf(String pool) throws Exception {
        return library.getWorker(pool).getDelegate().executeBlocking(RunSlotPoolsAtStartTest::limitOfThisThread, false)
                .toCompletionStage().toCompletableFuture().get(ANSWER_WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Duration limitOfThisThread() {
        VertxThread thread = (VertxThread) Thread.currentThread();
        return Duration.of(thread.maxExecTime(), thread.maxExecTimeUnit().toChronoUnit());
    }
}
