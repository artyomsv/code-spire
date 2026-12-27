package dev.codespire.workspace;

import java.io.IOException;

/** The end of the time that a caller gives to a piece of work. Whoever works asks it again and again. */
@FunctionalInterface
public interface TimeLimit {

    /** Work that may take as long as it takes. */
    TimeLimit NONE = () -> { };

    /** @throws IOException when the time is over; the caller that made the limit chooses which one */
    void check() throws IOException;
}
