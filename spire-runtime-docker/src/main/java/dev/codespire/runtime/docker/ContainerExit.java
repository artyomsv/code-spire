package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import java.time.Duration;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

/** One bounded wait for a container's end. */
final class ContainerExit {

    private ContainerExit() {
    }

    /**
     * @return empty when the container did not end in time, when the daemon gave no answer, and when this thread was told to
     *         stop; its interrupt flag is then set, because the library takes it away
     */
    static OptionalInt await(DockerClient client, String containerId, Duration limit) {
        try {
            return OptionalInt.of(client.waitContainerCmd(containerId).exec(new WaitContainerResultCallback())
                    .awaitStatusCode(limit.toSeconds(), TimeUnit.SECONDS));
        } catch (RuntimeException unobserved) {
            if (unobserved.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return OptionalInt.empty();
        }
    }
}
