package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.LoadImageAsyncCmd;
import com.github.dockerjava.api.model.LoadResponseItem;
import dev.codespire.runtime.RuntimeCallFailedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How a load ends with a daemon that is not at its best. Each stand-in gets the archive and the callback of the client. */
@Timeout(60)
class ArchiveLoadTest {
    private static final String KEY = "spire-test-load:TEST";
    /** More than the pipe holds, so a writer with no reader waits. */
    private static final byte[] LARGE = new byte[3 << 20];
    private static final Duration SHORT = Duration.ofSeconds(2);
    private static final Duration LONG = Duration.ofMinutes(5);
    private static final String LATE = "in the time that was left";

    private static void write(OutputStream out) {
        try {
            out.write(LARGE);
        } catch (IOException closed) {
            throw new UncheckedIOException(closed);
        }
    }

    private static String failureOf(BiConsumer<InputStream, ResultCallback<LoadResponseItem>> daemon,
            Consumer<OutputStream> archive, Duration limit) {
        return assertThrows(RuntimeCallFailedException.class,
                () -> new DockerLocalImages(client(daemon)).load(KEY, archive, limit)).getMessage();
    }

    @Test
    void aDaemonThatStopsReadingDoesNotHoldTheWriterPastTheLimit() {
        assertTrue(failureOf((archive, answer) -> { }, ArchiveLoadTest::write, SHORT).contains(LATE));
    }

    @Test
    void aDaemonThatTookEverythingAndNeverAnswersEndsAtTheLimit() {
        assertTrue(failureOf((archive, answer) -> Thread.startVirtualThread(() -> drain(archive)),
                ArchiveLoadTest::write, SHORT).contains(LATE));
    }

    /** The writer waits for room in the pipe, and nobody would make any. */
    @Test
    void aDaemonThatRefusesBeforeTheLastByteFreesTheWriterAtOnce() {
        String failure = failureOf((archive, answer) -> answer.onError(new IllegalStateException("TEST-daemon-words")),
                ArchiveLoadTest::write, LONG);

        assertFalse(failure.contains(LATE), failure);
        assertFalse(failure.contains("TEST-daemon-words"), failure);
    }

    /** A daemon that saw a plain end would take the part for a whole. */
    @Test
    void anArchiveThatIsNotWholeAtTheLimitReachesTheDaemonAsAnError() throws Exception {
        CompletableFuture<String> read = new CompletableFuture<>();
        CountDownLatch never = new CountDownLatch(1);

        String failure = failureOf((archive, answer) -> Thread.startVirtualThread(() -> read.complete(drain(archive))),
                out -> awaitUninterrupted(never), SHORT);
        String end = read.get(20, TimeUnit.SECONDS);
        never.countDown();

        assertTrue(failure.contains(LATE), failure);
        assertEquals("error", end);
    }

    /** As a source that does not hear an interrupt. */
    private static void awaitUninterrupted(CountDownLatch latch) {
        while (true) {
            try {
                latch.await();
                return;
            } catch (InterruptedException ignored) {
                // The load must end without this thread.
            }
        }
    }

    private static String drain(InputStream archive) {
        try {
            archive.transferTo(OutputStream.nullOutputStream());
            return "end";
        } catch (IOException broken) {
            return "error";
        }
    }

    @SuppressWarnings("unchecked") // LoadImageAsyncCmd.exec always takes a callback for LoadResponseItem.
    private static DockerClient client(BiConsumer<InputStream, ResultCallback<LoadResponseItem>> daemon) {
        return fake(DockerClient.class, (proxy, method, args) -> {
            if (!method.getName().equals("loadImageAsyncCmd")) throw new AssertionError(method);
            InputStream archive = (InputStream) args[0];
            return fake(LoadImageAsyncCmd.class, (command, called, callArgs) -> {
                if (!called.getName().equals("exec")) throw new AssertionError(called);
                daemon.accept(archive, (ResultCallback<LoadResponseItem>) callArgs[0]);
                return callArgs[0];
            });
        });
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
