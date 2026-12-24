package dev.codespire.worksource;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/** The times that trackers write: ISO 8601, and Jira's offset without a colon. */
public final class TrackerTime {
    private TrackerTime() {}

    /** Null when the tracker gave no time, or one that cannot be read. */
    public static Instant parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2")).toInstant();
        } catch (DateTimeParseException unreadable) {
            return null;
        }
    }
}
