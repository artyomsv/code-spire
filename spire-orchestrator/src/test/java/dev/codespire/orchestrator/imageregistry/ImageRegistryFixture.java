package dev.codespire.orchestrator.imageregistry;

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

/** The saved registries over the API. No answer may hold a secret, and no log line a secret or an address. */
abstract class ImageRegistryFixture {

    static final String PATH = "/api/settings/image-registries";

    static final String SECRET = "TEST-secret-never-shown";

    static final String HOST = "registry.invalid";

    @Inject
    DataSource dataSource;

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
    private static String printed(Throwable thrown) {
        StringWriter text = new StringWriter();
        thrown.printStackTrace(new PrintWriter(text, true));
        return text.toString();
    }

    @BeforeEach
    void startWithNone() throws SQLException {
        sql("DELETE FROM image_registry");
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        Logger.getLogger("").removeHandler(capture);
        sql("DELETE FROM image_registry");
        assertFalse(logged.stream().anyMatch(line -> line.contains("never-shown")), "a secret is in the log");
        assertFalse(logged.stream().anyMatch(line -> line.contains(HOST)), "an address is in the log");
    }

    List<String> logged() {
        return List.copyOf(logged);
    }

    /** What the form sends for a new registry. */
    static Map<String, Object> registry(String address, String path) {
        Map<String, Object> input = new HashMap<>();
        input.put("address", address);
        input.put("path", path);
        input.put("username", "TEST-robot");
        input.put("secret", SECRET);
        return input;
    }

    static Map<String, Object> with(Map<String, Object> input, String field, Object value) {
        input.put(field, value);
        return input;
    }

    static ValidatableResponse read() {
        return answered(given().when().get(PATH).then().statusCode(200));
    }

    static ValidatableResponse add(Object input) {
        return answered(given().contentType("application/json").body(input).when().post(PATH).then());
    }

    static ValidatableResponse change(String id, Object input) {
        return answered(given().contentType("application/json").body(input).when().put(PATH + "/" + id).then());
    }

    static ValidatableResponse select(String id) {
        return answered(given().when().put(PATH + "/" + id + "/selected").then());
    }

    static ValidatableResponse delete(String id, long revision) {
        return answered(given().queryParam("revision", revision).when().delete(PATH + "/" + id).then());
    }

    static ValidatableResponse test(Object input) {
        return answered(given().contentType("application/json").body(input).when().post(PATH + "/test").then());
    }

    private static ValidatableResponse answered(ValidatableResponse response) {
        return response.body(not(containsString("never-shown")));
    }

    /** @return the id of the new registry */
    static String added(String address, String path) {
        return add(registry(address, path)).statusCode(200).extract()
                .path("find { it.address == '" + address + "' && it.path == '" + path + "' }.id");
    }

    void sql(String statement) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            ps.execute();
        }
    }

    /** The first column of each row. */
    List<String> rows(String query) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(query);
             ResultSet rs = ps.executeQuery()) {
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
            return rows;
        }
    }
}
