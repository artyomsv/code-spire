package dev.codespire.runworker;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Everything that a class gives to its log: the text, what is filled in, and the whole exception. */
final class LoggedText extends Handler {
    private final StringWriter text = new StringWriter();

    private LoggedText() {
    }

    static String of(Class<?> category, Runnable work) {
        LoggedText listener = new LoggedText();
        Logger log = Logger.getLogger(category.getName());
        log.addHandler(listener);
        try {
            work.run();
        } finally {
            log.removeHandler(listener);
        }
        return listener.text.toString();
    }

    @Override
    public void publish(LogRecord entry) {
        PrintWriter out = new PrintWriter(text, true);
        out.println(entry.getMessage() + " " + Arrays.toString(entry.getParameters()));
        if (entry.getThrown() != null) {
            entry.getThrown().printStackTrace(out);
        }
    }

    @Override
    public void flush() {
        // Nothing is buffered.
    }

    @Override
    public void close() {
        // Nothing is open.
    }
}
