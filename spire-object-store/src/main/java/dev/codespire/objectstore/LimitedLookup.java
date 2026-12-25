package dev.codespire.objectstore;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A name lookup with a time limit, which the lookup of the machine does not have. Each one has a thread of its own, so one
 * that hangs holds up its caller for the limit, and nobody else.
 */
record LimitedLookup(HostLookup lookup, Duration limit) implements HostLookup {

    /** @throws UnknownHostException also when the limit passed, or the caller was interrupted */
    @Override
    public InetAddress[] lookup(String host) throws UnknownHostException {
        FutureTask<InetAddress[]> answer = new FutureTask<>(() -> lookup.lookup(host));
        Thread.ofPlatform().daemon().name("store-name-lookup").start(answer);
        try {
            return answer.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            answer.cancel(true);
            throw new UnknownHostException("the lookup took too long");
        } catch (InterruptedException stopping) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            throw new UnknownHostException("the lookup was interrupted");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof UnknownHostException unknown) {
                throw unknown;
            }
            throw new ObjectStoreException(StoreFault.OTHER);
        }
    }
}
