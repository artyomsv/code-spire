package dev.codespire.runtime;

import java.util.List;

/** Lines retained by a bounded proxy log read and whether the reader reached the end. */
public record ProxyLog(List<String> lines, boolean complete) {
    public ProxyLog {
        lines = List.copyOf(lines);
    }
}
