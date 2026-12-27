package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.util.Set;

/**
 * Whether the stored findings of a review can be read. {@link ReviewProjection} reads a damaged column as an empty list,
 * which looks like a review with nothing open, so whoever decides or reports what is open asks here first.
 */
@ApplicationScoped
public class ReviewEvidence {

    private static final Set<String> SEVERITIES = Set.of("critical", "warning", "suggestion", "nit");
    private static final Set<String> RECONCILED = Set.of("RESOLVED", "STILL_OPEN", "ACKNOWLEDGED", "SUPERSEDED", "UNCHANGED");

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** The columns of one review row as stored; each is null until something is written there. */
    public record Stored(String reviewId, String findings, String open, String reconciliation) {
    }

    /** Whether a completed review's findings are all there: its two finding lists are written before it completes. */
    public boolean complete(Stored stored) {
        return stored.findings() != null && stored.open() != null && undamaged(stored);
    }

    /** Whether everything that is stored can be read; a review that has not finished may have stored nothing yet. */
    public boolean undamaged(Stored stored) {
        String review = stored.reviewId();
        return findingsReadable(stored.findings(), review) && findingsReadable(stored.open(), review)
                && reconciliationReadable(stored.reconciliation(), review);
    }

    private boolean findingsReadable(String stored, String review) {
        if (stored == null) {
            return true;
        }
        JsonNode entries = decoded(stored, review, ReviewDetail.FindingView.class);
        if (entries == null) {
            return false;
        }
        for (JsonNode entry : entries) {
            if (!finding(entry)) {
                return false;
            }
        }
        return true;
    }

    private boolean reconciliationReadable(String stored, String review) {
        if (stored == null) {
            return true;
        }
        JsonNode entries = decoded(stored, review, ReviewProjection.ReconciliationEntry.class);
        if (entries == null) {
            return false;
        }
        for (JsonNode entry : entries) {
            if (!finding(entry) || !RECONCILED.contains(entry.path("status").asText())) {
                return false;
            }
        }
        return true;
    }

    private static boolean finding(JsonNode entry) {
        return entry.isObject() && entry.path("loc").isTextual() && entry.path("msg").isTextual()
                && SEVERITIES.contains(entry.path("sev").asText());
    }

    /**
     * The stored list, or null when it is not one, or when {@link ReviewProjection} could not read it as a list of
     * {@code type}: one field of a wrong type makes it drop the whole list. A row written before encryption is read as it is.
     */
    private JsonNode decoded(String stored, String review, Class<?> type) {
        String json;
        try {
            json = encryption.decryptString(stored, review);
        } catch (RuntimeException legacy) {
            json = stored;
        }
        try {
            JsonNode array = mapper.readTree(json);
            if (!array.isArray()) {
                return null;
            }
            mapper.readerForListOf(type).readValue(json);
            return array;
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }
}
