package dev.codespire.orchestrator.dlq;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;

/** Keep only safe diagnostics. Database messages and suppressed close failures can include row values. */
final class DlqStorageFailure extends IllegalStateException {
    private final Diagnosis diagnosis;

    DlqStorageFailure(UUID id, SQLException failure, String payload) {
        this(id, diagnose(failure, payload));
    }

    private DlqStorageFailure(UUID id, Diagnosis diagnosis) {
        super("Failed to record dead-letter entry " + id + diagnosis.details());
        this.diagnosis = diagnosis;
    }

    DlqStorageFailure(String operation, UUID id, Exception failure) {
        super(operation + " " + id + " (" + describe(failure) + ")");
        diagnosis = new Diagnosis(false, failure.getClass().getName(), null);
    }

    static String describe(Exception failure) {
        if (failure instanceof DlqStorageFailure safe) return safe.getMessage();
        String type = failure.getClass().getSimpleName();
        return failure instanceof SQLException sql ? type + " SQLState " + sql.getSQLState() : type;
    }

    record Diagnosis(boolean rejected, String exceptionClass, String state) {
        Diagnosis {
            if (state == null || !state.matches("[A-Z0-9]{5}")) state = "unknown";
        }

        String details() {
            return " exception=" + exceptionClass + " SQLSTATE=" + state;
        }
    }

    // A JDBC wrapper may have no state of its own. Conflicting states make the diagnosis uncertain.
    static Diagnosis diagnose(Throwable failure, String payload) {
        if (failure instanceof DlqStorageFailure safe) return safe.diagnosis;
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(failure);
        Diagnosis result = new Diagnosis(false, failure.getClass().getName(), null);
        while (!pending.isEmpty()) {
            Throwable cause = pending.remove();
            if (!seen.add(cause)) {
                continue;
            }
            if (cause.getCause() != null) {
                pending.add(cause.getCause());
            }
            if (!(cause instanceof SQLException sql)) {
                continue;
            }
            if (sql.getNextException() != null) {
                pending.add(sql.getNextException());
            }
            String state = sql.getSQLState();
            if (state != null && !isContentState(state, payload)) {
                return new Diagnosis(false, sql.getClass().getName(), state);
            }
            if (state != null || !result.rejected()) {
                result = new Diagnosis(state != null, sql.getClass().getName(), state);
            }
        }
        return result;
    }

    private static boolean isContentState(String state, String payload) {
        return (state.length() == 5 && state.startsWith("22"))
                || (payload == null && state.equals("23502"));
    }
}
