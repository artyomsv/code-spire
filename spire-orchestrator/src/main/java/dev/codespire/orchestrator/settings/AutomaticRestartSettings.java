package dev.codespire.orchestrator.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * The stored {@link AutomaticRestart}: one {@code app_setting} row holding a JSON object, so its five values are saved
 * and read together. Read fresh on every use, so a change needs no restart of the service.
 *
 * <p>No row means the defaults. A failed read and a damaged row mean "start nothing new" ({@link #current} is empty),
 * never the defaults: a restart can be paid for, so the answer that does not spend is the safe one.
 */
@ApplicationScoped
public class AutomaticRestartSettings {

    private static final Logger LOG = Logger.getLogger(AutomaticRestartSettings.class);

    /** {@code app_setting} key. No row means {@link AutomaticRestart#DEFAULT}. */
    public static final String KEY = "review.automatic-restart";

    /** Strict on numbers: 7.5 is damage, never cut to 7. */
    private static final ObjectMapper JSON =
            new ObjectMapper().disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    @Inject
    AppSettingRepository settings;

    /** What applies now, or empty when it cannot be known: the caller then starts nothing new. */
    public Optional<AutomaticRestart> current() {
        Optional<String> stored;
        try {
            stored = settings.getStrictly(KEY);
        } catch (AppSettingRepository.ReadFailed e) {
            LOG.warnf(e.getCause(), "app_setting %s could not be read; no review is restarted until it can be", KEY);
            return Optional.empty();
        }
        return stored.isEmpty() ? Optional.of(AutomaticRestart.DEFAULT) : accepted(stored.orElseThrow());
    }

    /**
     * Whether a skipped review starts again by itself, read in the caller's transaction. A failed read throws: it says
     * nothing about the setting. A damaged row starts nothing, so it is no.
     */
    public static boolean restartsSkipped(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM app_setting WHERE key = ?")) {
            ps.setString(1, KEY);
            try (ResultSet rs = ps.executeQuery()) {
                Optional<String> stored = rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
                return (stored.isEmpty() ? Optional.of(AutomaticRestart.DEFAULT) : accepted(stored.orElseThrow()))
                        .filter(AutomaticRestart::skipped).isPresent();
            }
        }
    }

    /** {@link #current}, or the defaults: for a screen and for the time of a next read, never to decide a start. */
    public AutomaticRestart orDefault() {
        return current().orElse(AutomaticRestart.DEFAULT);
    }

    /** Whether a row is stored that cannot be used, so the settings screen offers to replace it. */
    public boolean damaged() {
        return settings.get(KEY).filter(stored -> accepted(stored).isEmpty()).isPresent();
    }

    /** Stores accepted values; check {@link AutomaticRestart#refusal} first. */
    public void set(AutomaticRestart values) {
        values.refusal().ifPresent(reason -> {
            throw new IllegalArgumentException(reason);
        });
        try {
            settings.set(KEY, JSON.writeValueAsString(new Stored(values.skipped(), values.failed(),
                    values.intervalMinutes(), values.windowHours(), values.maximum())));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("The automatic restart settings could not be written as JSON", impossible);
        }
    }

    /** The row's shape. Boxed, so a missing value is damage and never a silent off or 0. */
    record Stored(Boolean skipped, Boolean failed, Integer intervalMinutes, Integer windowHours,
                          Integer maximum) {

        boolean complete() {
            return skipped != null && failed != null && intervalMinutes != null && windowHours != null && maximum != null;
        }
    }

    private static Optional<AutomaticRestart> accepted(String stored) {
        try {
            Stored row = JSON.readValue(stored, Stored.class);
            if (row != null && row.complete()) {
                AutomaticRestart values = new AutomaticRestart(row.skipped(), row.failed(), row.intervalMinutes(),
                        row.windowHours(), row.maximum());
                if (values.refusal().isEmpty()) return Optional.of(values);
            }
        } catch (JsonProcessingException damaged) {
            LOG.debugf(damaged, "app_setting %s is not the expected JSON", KEY);
        }
        LOG.warnf("app_setting %s holds a damaged value; no review is restarted until it is saved again in"
                + " Settings -> General", KEY);
        return Optional.empty();
    }
}
