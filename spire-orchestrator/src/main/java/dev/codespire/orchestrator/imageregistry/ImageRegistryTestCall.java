package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.ImageStore;
import dev.codespire.imagestore.ImageStoreException;
import dev.codespire.imagestore.ImageStoreFault;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tries a registry while a person waits. The image store has a limit for each of its requests, and a test is about ten of
 * them, so this class ends the whole of it before a browser or a proxy gives up.
 */
@ApplicationScoped
class ImageRegistryTestCall {

    /** For the test alone. The clean-up of one that has just ended can add 3 seconds to the answer, and does not change it. */
    private static final Duration LIMIT = Duration.ofSeconds(30);

    /** @return why the registry cannot be used, or empty when an image was saved there and read back */
    Optional<ImageStoreFault> run(RegistryLogin login) {
        ImageStore store = new ImageStore();
        return within(LIMIT, () -> store.test(login), store::close);
    }

    /** @param stop ends a test that still runs: an interrupt alone does not end a read from a socket */
    static Optional<ImageStoreFault> within(Duration limit, Runnable test, Runnable stop) {
        FutureTask<Optional<ImageStoreFault>> answer = new FutureTask<>(() -> faultOf(test));
        Thread.ofPlatform().daemon().name("image-registry-test").start(answer);
        try {
            return answer.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            return Optional.of(ImageStoreFault.TIMED_OUT);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return Optional.of(ImageStoreFault.STOPPED);
        } catch (ExecutionException broken) {
            // Its text could hold the address or the login.
            throw new IllegalStateException("The image registry test broke", WithoutText.of(broken));
        } finally {
            answer.cancel(true);
            stop.run();
        }
    }

    private static Optional<ImageStoreFault> faultOf(Runnable test) {
        try {
            test.run();
            return Optional.empty();
        } catch (ImageStoreException failed) {
            return Optional.of(failed.fault());
        }
    }
}
