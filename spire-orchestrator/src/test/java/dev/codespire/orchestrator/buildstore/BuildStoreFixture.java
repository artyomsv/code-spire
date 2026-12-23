package dev.codespire.orchestrator.buildstore;

import dev.codespire.encryption.EncryptionService;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The build storage setting over the API. No answer and no log line of any of these tests may hold a key. */
abstract class BuildStoreFixture {

    static final String PATH = "/api/settings/build-store";

    static final String ACCESS_KEY = "TEST-access-never-shown-WXYZ";
    static final String SECRET_KEY = "TEST-secret-never-shown";

    /** A name that no DNS server knows, so a save looks nothing up. */
    static final String ENDPOINT = "https://store.invalid";

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    private final List<String> logged = Collections.synchronizedList(new ArrayList<>());

    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord line) {
            String text = line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage();
            logged.add(text + (line.getThrown() == null ? "" : " " + printed(line.getThrown())));
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    /** With every cause and every suppressed exception, as a logger prints it. */
    static String printed(Throwable thrown) {
        StringWriter text = new StringWriter();
        thrown.printStackTrace(new PrintWriter(text, true));
        return text.toString();
    }

    @BeforeEach
    void startOnDisk() throws SQLException {
        clear();
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        Logger.getLogger("").removeHandler(capture);
        clear();
        assertFalse(logged.stream().anyMatch(line -> line.contains("never-shown")), "a key is in the log");
    }

    List<String> logged() {
        return List.copyOf(logged);
    }

    private void clear() throws SQLException {
        sql("UPDATE build_store_selection SET selected_id = NULL");
        sql("DELETE FROM build_store");
    }

    /** What the form sends for a store, with keys and with the revision that is current now. */
    static Map<String, Object> store(String bucket, String path) {
        Map<String, Object> input = new HashMap<>();
        input.put("kind", "S3");
        input.put("endpoint", ENDPOINT);
        input.put("region", "");
        input.put("bucket", bucket);
        input.put("path", path);
        input.put("pathStyle", true);
        input.put("accessKey", ACCESS_KEY);
        input.put("secretKey", SECRET_KEY);
        input.put("revision", revision());
        return input;
    }

    static Map<String, Object> withoutKeys(Map<String, Object> input) {
        input.put("accessKey", "");
        input.put("secretKey", null);
        return input;
    }

    static Map<String, Object> with(Map<String, Object> input, String field, Object value) {
        input.put(field, value);
        return input;
    }

    static Map<String, Object> disk() {
        return new HashMap<>(Map.of("kind", "DISK", "revision", revision()));
    }

    static int revision() {
        return read().extract().path("revision");
    }

    static ValidatableResponse read() {
        return answered(given().when().get(PATH).then().statusCode(200));
    }

    static ValidatableResponse save(Object input) {
        return answered(given().contentType("application/json").body(input).when().put(PATH).then());
    }

    static ValidatableResponse test(Object input) {
        return answered(given().contentType("application/json").body(input).when().post(PATH + "/test").then());
    }

    static ValidatableResponse answered(ValidatableResponse response) {
        return response.body(not(containsString("never-shown")));
    }

    void sql(String statement, Object... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) {
                ps.setObject(i + 1, values[i]);
            }
            ps.execute();
        }
    }

    /** One text for each row of the query, its columns joined with a bar. */
    List<String> rows(String query) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(query);
             ResultSet rs = ps.executeQuery()) {
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    columns.add(rs.getString(i));
                }
                rows.add(String.join("|", columns));
            }
            return rows;
        }
    }
}
