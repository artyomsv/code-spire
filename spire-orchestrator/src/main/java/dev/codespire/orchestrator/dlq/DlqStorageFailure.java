package dev.codespire.orchestrator.dlq;

import java.sql.SQLException;
import java.util.UUID;

/** Keep only safe diagnostics. Database messages and suppressed close failures can include row values. */
final class DlqStorageFailure extends IllegalStateException {
    DlqStorageFailure(String operation, UUID id, Exception failure) {
        super(operation + " " + id + " (" + describe(failure) + ")");
    }

    static String describe(Exception failure) {
        if (failure instanceof DlqStorageFailure safe) return safe.getMessage();
        String type = failure.getClass().getSimpleName();
        return failure instanceof SQLException sql ? type + " SQLState " + sql.getSQLState() : type;
    }
}
