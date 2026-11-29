package dev.codespire.publisher;

import java.io.PrintStream;

/** Where a command prints: its one result line on {@code out}, a refusal of its arguments on {@code err}. */
record Streams(PrintStream out, PrintStream err) {

    static Streams system() {
        return new Streams(System.out, System.err);
    }
}
