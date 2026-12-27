package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

/** Selects build stores over the API, as an admin does. Nothing calls the store: its name is in no DNS. */
record SelectedStores(DataSource dataSource) {

    static final String SETTING = "/api/settings/build-store";
    static final String SECRET_KEY = "TEST-store-secret";

    /** @return the id of the store with this path */
    UUID select(String path) throws SQLException {
        Map<String, Object> input = new HashMap<>(Map.of("kind", "S3", "endpoint", "https://store.invalid", "region", "",
                "bucket", "test-bucket", "path", path, "pathStyle", true, "accessKey", "TEST-store-access",
                "secretKey", SECRET_KEY));
        save(input);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT selected_id FROM build_store_selection");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getObject(1, UUID.class);
        }
    }

    void selectDisk() {
        save(new HashMap<>(Map.of("kind", "DISK")));
    }

    private static void save(Map<String, Object> input) {
        input.put("revision", given().get(SETTING).then().statusCode(200).extract().<Integer>path("revision"));
        given().contentType("application/json").body(input).put(SETTING).then().statusCode(200);
    }

    void clear() throws SQLException {
        try (Connection c = dataSource.getConnection(); var statement = c.createStatement()) {
            statement.executeUpdate("UPDATE build_store_selection SET selected_id = NULL");
            statement.executeUpdate("DELETE FROM build_store");
        }
    }
}
