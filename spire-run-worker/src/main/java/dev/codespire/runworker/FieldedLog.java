package dev.codespire.runworker;

import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

import java.util.HashMap;
import java.util.Map;

/**
 * A log line whose context is in MDC fields, not in its text (observability-and-logging.md), so the JSON log can be
 * searched by them. A field the caller already had in the MDC (a run id) is put back as it was after the line.
 */
final class FieldedLog {

    /** The simple name of a caught exception's class; never its message, which can quote a secret. */
    static final String EXCEPTION_CLASS = "exceptionClass";

    private FieldedLog() {
    }

    static void warn(Logger log, String message, Map<String, String> fields) {
        withFields(fields, () -> log.warn(message));
    }

    static void error(Logger log, String message, Map<String, String> fields) {
        withFields(fields, () -> log.error(message));
    }

    static void info(Logger log, String message, Map<String, String> fields) {
        withFields(fields, () -> log.info(message));
    }

    /** Writes {@code line} with {@code fields} in the MDC, then puts back what the MDC held before. */
    private static void withFields(Map<String, String> fields, Runnable line) {
        Map<String, Object> previous = new HashMap<>();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            previous.put(field.getKey(), MDC.get(field.getKey()));
            MDC.put(field.getKey(), field.getValue());
        }
        try {
            line.run();
        } finally {
            previous.forEach((key, value) -> {
                if (value == null) {
                    MDC.remove(key);
                } else {
                    MDC.put(key, value);
                }
            });
        }
    }

    /** The fields of a caught exception: its class only. */
    static Map<String, String> exception(Exception caught) {
        return Map.of(EXCEPTION_CLASS, caught.getClass().getSimpleName());
    }
}
