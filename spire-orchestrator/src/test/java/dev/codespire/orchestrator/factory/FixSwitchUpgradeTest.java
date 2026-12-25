package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The first start after the upgrade keeps {@code /fix} on where the two variables had it on, and only the first one does. */
@QuarkusTest
class FixSwitchUpgradeTest {

    @Inject
    FixSettings settings;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    DataSource dataSource;

    private UUID repository;

    /**
     * The application under test has had its first start, so the mark is taken away as an older database has none. Before the
     * first test only that start can have written it, so without its observer this fails.
     */
    @BeforeEach
    void anUpgradedDatabase() throws SQLException {
        assertTrue(marked(), "the start of the application writes the mark");
        sql("DELETE FROM app_setting WHERE key = ?", FixSwitchUpgrade.SEEDED);
        repository = repositories.create(new RepositoryInput("github", "https://forge.example.test", "TEST-fix-upgrade",
                "TEST-repo-" + UUID.randomUUID().toString().substring(0, 8), true, null, null)).id();
    }

    /** The seeding takes every repository of the database, so the rows of other suites' repositories go too. */
    @AfterEach
    void cleanUp() throws SQLException {
        sql("DELETE FROM repository_fix_settings WHERE updated_by = ?", FixSwitchUpgrade.SEEDED_BY);
        sql("DELETE FROM repository WHERE id = ?", repository);
        sql("INSERT INTO app_setting (key, value) VALUES (?, 'true') ON CONFLICT (key) DO NOTHING", FixSwitchUpgrade.SEEDED);
    }

    private void sql(String statement, Object value) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            ps.setObject(1, value);
            ps.executeUpdate();
        }
    }

    private boolean marked() throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_setting WHERE key = ?")) {
            ps.setString(1, FixSwitchUpgrade.SEEDED);
            return ps.executeQuery().next();
        }
    }

    private FixSwitchUpgrade.Seeded start(String harness, String model) {
        return upgrade(harness, model).seedOnce();
    }

    /** What the start of the application logs with these variables. */
    private List<String> startLog(String harness, String model) {
        List<String> logged = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord line) {
                String text = line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage();
                logged.add(line.getLevel() + " " + text);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger(FixSwitchUpgrade.class.getName());
        logger.addHandler(capture);
        try {
            upgrade(harness, model).onStart(new StartupEvent());
        } finally {
            logger.removeHandler(capture);
        }
        return logged;
    }

    private FixSwitchUpgrade upgrade(String harness, String model) {
        FixSwitchUpgrade upgrade = new FixSwitchUpgrade();
        upgrade.dataSource = dataSource;
        upgrade.config = new FactoryConfig() {
            @Override public Map<String, String> agentImage() { return Map.of(); }
            @Override public long wallClockSeconds() { return 1; }
            @Override public long reviewWallClockSeconds() { return 1; }
            @Override public long reviewWallClockMaxSeconds() { return 1; }
            @Override public Fix fix() {
                return new Fix() {
                    @Override public Optional<String> harness() { return Optional.ofNullable(harness); }
                    @Override public Optional<String> model() { return Optional.ofNullable(model); }
                };
            }
        };
        return upgrade;
    }

    @Test
    void bothVariablesSwitchOnTheRepositoriesThatExist() {
        FixSwitchUpgrade.Seeded seeded = start("codex", "TEST-model");

        assertTrue(settings.get(repository).enabled());
        assertEquals("upgrade", settings.get(repository).updatedBy());
        assertTrue(seeded.switchedOn() >= 1, seeded.toString());
        assertTrue(seeded.withoutSetup() >= 1, "this one has no build setup: " + seeded);
    }

    /** Every start warns while a variable is set; only the first one switches anything on and says how many. */
    @Test
    void theStartSwitchesOnAndNamesTheNewPlace() {
        List<String> first = startLog("codex", "TEST-model");

        assertTrue(settings.get(repository).enabled());
        assertEquals(2, first.size(), first.toString());
        assertTrue(first.getFirst().startsWith("WARN"), first.toString());
        assertTrue(first.getFirst().contains("Settings → Repositories, on the Factory tab"), first.toString());
        assertTrue(first.getLast().contains("have no build setup"), first.toString());

        assertEquals(List.of(first.getFirst()), startLog("codex", "TEST-model"));
        assertEquals(List.of(first.getFirst()), startLog("codex", null));
    }

    @Test
    void aStartWithoutTheVariablesSaysNothing() throws SQLException {
        assertEquals(List.of(), startLog(null, " "));
        assertTrue(marked());
    }

    /** The variables stay in the environment for a release: a later start must not undo what a person chose. */
    @Test
    void aLaterOffStaysOff() {
        start("codex", "TEST-model");
        settings.save(repository, new FixSettings.Input(1, false), "TEST-operator");

        assertEquals(FixSwitchUpgrade.Seeded.NOTHING, start("codex", "TEST-model"));
        assertFalse(settings.get(repository).enabled());
    }

    /** With one of them missing every {@code /fix} was refused, so there is nothing to keep on. */
    @Test
    void oneVariableAloneSwitchesNothingOn() {
        for (String[] pair : new String[][] {{"codex", null}, {null, "TEST-model"}, {"codex", " "}, {null, null}}) {
            try {
                sql("DELETE FROM app_setting WHERE key = ?", FixSwitchUpgrade.SEEDED);
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
            assertEquals(FixSwitchUpgrade.Seeded.NOTHING, start(pair[0], pair[1]));
            assertEquals(0, settings.get(repository).revision());
        }
    }

    /** A variable that somebody sets after the first start is not the old configuration, and it switches nothing on. */
    @Test
    void variablesSetAfterTheFirstStartDoNothing() {
        start(null, null);

        assertEquals(FixSwitchUpgrade.Seeded.NOTHING, start("codex", "TEST-model"));
        assertFalse(settings.get(repository).enabled());
    }
}
