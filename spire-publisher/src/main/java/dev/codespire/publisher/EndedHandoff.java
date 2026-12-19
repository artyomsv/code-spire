package dev.codespire.publisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The handoff of an agent that has ended ({@code spire-publish --agent-ended}): the publisher runs after the agent, not
 * beside it, so nothing is waited for, whether the agent wrote DONE or was stopped before it could.
 */
final class EndedHandoff {

    private EndedHandoff() {
    }

    /** @return whether the publication succeeded, or there was nothing to publish */
    static boolean publish(Path handoff, PublishCycle cycle) throws IOException {
        // The watcher reads a missing directory as "nothing yet". Here that would report a disk that is not mounted as
        // an agent that changed nothing.
        if (!Files.isDirectory(handoff)) {
            throw new NotDirectoryException(handoff.toString());
        }
        List<Path> bundles = new ArrayList<>();
        new HandoffWatcher(handoff).poll(bundles::add);
        return cycle.handleAll(bundles);
    }
}
