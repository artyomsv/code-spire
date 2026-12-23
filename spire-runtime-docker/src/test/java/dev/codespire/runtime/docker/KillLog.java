package dev.codespire.runtime.docker;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** What {@link ContainerKill} logs while open. */
final class KillLog extends Handler {

    /** Held: java.util.logging keeps only a weak reference to a logger, and its handlers go with it. */
    private final Logger logger = Logger.getLogger(ContainerKill.class.getName());

    private final List<String> said = new CopyOnWriteArrayList<>();

    void open() {
        logger.addHandler(this);
    }

    List<String> said() {
        return List.copyOf(said);
    }

    @Override
    public void publish(LogRecord entry) {
        said.add(entry.getMessage());
    }

    @Override
    public void flush() {
        // Nothing is buffered.
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
