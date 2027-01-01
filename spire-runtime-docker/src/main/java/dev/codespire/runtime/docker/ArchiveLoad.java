package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.LoadResponseItem;
import dev.codespire.runtime.RuntimeCallFailedException;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * One load of an archive into the daemon, with one time limit for all of it. The archive is written in a thread of its
 * own and the daemon reads in a thread of the Docker client, so the caller can leave both when the time is over.
 *
 * <p>A load that is closed before its archive is whole ends the daemon's read with an error and not with an end: the
 * daemon must not take a part of it for a whole.
 */
final class ArchiveLoad implements AutoCloseable {
    private final String key;
    private final long deadline;
    private final ArchivePipe pipe = new ArchivePipe();
    private final Answer answer = new Answer(pipe);

    ArchiveLoad(String key, Duration limit) throws IOException {
        this.key = key;
        this.deadline = System.nanoTime() + limit.toNanos();
    }

    /** @throws RuntimeCallFailedException when the daemon did not take the archive, or not in time */
    void run(DockerClient client, Consumer<OutputStream> archive) {
        client.loadImageAsyncCmd(pipe.input()).exec(answer);
        FutureTask<Void> writing = new FutureTask<>(() -> {
            archive.accept(pipe.output());
            pipe.finish();
            return null;
        });
        Thread.ofVirtual().name("image-archive").start(writing);
        try {
            awaitWritten(writing);
            if (!answer.awaitCompletion(left(), TimeUnit.NANOSECONDS)) {
                throw late();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException("interrupted while the daemon took the image " + key);
        } finally {
            writing.cancel(true);
        }
        if (answer.refused) {
            throw new RuntimeCallFailedException("the daemon did not take the archive of the image " + key);
        }
    }

    private void awaitWritten(FutureTask<Void> writing) throws InterruptedException {
        try {
            writing.get(left(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException tooSlow) {
            throw late();
        } catch (ExecutionException failed) {
            if (answer.refused) {
                // The daemon ended the transfer first, and the archive only saw its reader go.
                return;
            }
            throw asThrown(failed.getCause());
        }
    }

    private RuntimeException asThrown(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        return failure instanceof RuntimeException own ? own
                : new RuntimeCallFailedException("the archive of the image " + key + " could not be sent to the daemon");
    }

    private RuntimeCallFailedException late() {
        return new RuntimeCallFailedException("the image " + key + " was not loaded in the time that was left");
    }

    private long left() {
        return Math.max(0, deadline - System.nanoTime());
    }

    @Override
    public void close() throws IOException {
        pipe.close();
        answer.close();
    }

    /** Discards every text of the daemon: the default handler of the client logs it. */
    private static final class Answer extends ResultCallback.Adapter<LoadResponseItem> {
        private final ArchivePipe pipe;
        private volatile boolean refused;

        Answer(ArchivePipe pipe) {
            this.pipe = pipe;
        }

        @Override
        public void onNext(LoadResponseItem item) {
            if (item.isErrorIndicated()) {
                refused = true;
            }
        }

        @Override
        public void onError(Throwable error) {
            refused = true;
            onComplete();
        }

        /** An answer before the last byte: the writer must not wait for a reader that is gone. */
        @Override
        public void onComplete() {
            pipe.stopReading();
            super.onComplete();
        }
    }
}
