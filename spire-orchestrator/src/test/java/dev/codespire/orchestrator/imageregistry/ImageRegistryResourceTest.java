package dev.codespire.orchestrator.imageregistry;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading and saving registries: which one is selected, and when a saved secret may be used. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ImageRegistryResourceTest extends ImageRegistryFixture {

    @Inject
    ImageRegistries registries;

    @Inject
    ImageRegistryRows table;

    @Test
    void theSecretIsNeverInAnAnswer() throws SQLException {
        String id = add(registry(HOST, "team")).statusCode(200).extract().path("[0].id");

        read().body("$", hasSize(1)).body("[0].size()", equalTo(7)).body("[0].id", equalTo(id))
                .body("[0].address", equalTo(HOST)).body("[0].path", equalTo("team"))
                .body("[0].username", equalTo("TEST-robot")).body("[0].secretSet", equalTo(true))
                .body("[0].selected", equalTo(true)).body("[0].revision", equalTo(1));
        assertFalse(rows("SELECT r::text FROM image_registry r").getFirst().contains("never-shown"),
                "the secret is readable in the table");
        assertEquals(List.of("test-admin"), rows("SELECT updated_by FROM image_registry"));
    }

    @Test
    void theFirstRegistryIsSelectedAndOnlyOneCanBe() {
        assertFalse(registries.hasSelected());
        String first = added("a.invalid", "");
        String second = added("b.invalid", "");
        read().body("selected", contains(true, false));

        select(second).statusCode(200).body("selected", contains(false, true)).body("revision", contains(1, 1));
        select(second).statusCode(200).body("selected", contains(false, true));
        assertTrue(registries.hasSelected());

        delete(second, 1).statusCode(200).body("id", contains(first)).body("selected", contains(false));
        assertFalse(registries.hasSelected(), "nobody chose the one that is left");
        added("c.invalid", "");
        read().body("selected", contains(false, false));
    }

    @Test
    void ofTwoFirstRegistriesAtOnceOneIsSelected() throws Exception {
        try (ExecutorService admins = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 5; round++) {
                sql("DELETE FROM image_registry");
                List<Callable<Integer>> saves = List.of(
                        () -> add(registry("a.invalid", "")).extract().statusCode(),
                        () -> add(registry("b.invalid", "")).extract().statusCode());
                for (Future<Integer> answer : admins.invokeAll(saves)) {
                    assertEquals(200, answer.get());
                }
                assertEquals(List.of("1"), rows("SELECT count(*) FROM image_registry WHERE selected"));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"address, other.invalid", "path, other", "username, TEST-other"})
    void anEditWithoutASecretKeepsItOnlyForTheSameHostPathAndUser(String field, String value) throws SQLException {
        String id = added(HOST, "team");
        String before = rows("SELECT secret FROM image_registry").getFirst();

        change(id, with(with(with(registry(HOST, "team"), "secret", ""), "revision", 1), field, value)).statusCode(400)
                .body("reason", equalTo("registry_secret_required"));
        assertEquals(before, rows("SELECT secret FROM image_registry").getFirst());

        change(id, with(with(registry(HOST, "team"), "secret", null), "revision", 1)).statusCode(200)
                .body("[0].secretSet", equalTo(true)).body("[0].revision", equalTo(2));
        change(id, with(with(registry(HOST, "team"), "revision", 2), field, value)).statusCode(200)
                .body("[0]." + field, equalTo(value)).body("[0].secretSet", equalTo(true))
                .body("[0].selected", equalTo(true));
    }

    /** Somebody who can write to the table wants the login at an address of their own, or under another name. */
    @ParameterizedTest
    @CsvSource({"host, moved.invalid", "path_prefix, moved", "username, TEST-moved"})
    void aLoginThatWasChangedInTheTableAsksForItsSecretAgain(String column, String value) throws SQLException {
        String id = added(HOST, "team");
        sql("UPDATE image_registry SET " + column + " = '" + value + "'");

        String address = column.equals("host") ? value : HOST;
        String path = column.equals("path_prefix") ? value : "team";
        String username = column.equals("username") ? value : "TEST-robot";
        read().body("[0].secretSet", equalTo(false));
        change(id, with(with(with(registry(address, path), "username", username), "secret", ""), "revision", 1))
                .statusCode(400).body("reason", equalTo("registry_secret_required"));
        change(id, with(with(registry(address, path), "username", username), "revision", 1)).statusCode(200)
                .body("[0].secretSet", equalTo(true));
    }

    @ParameterizedTest
    @CsvSource({
            "https://registry.example.com/, '', registry.example.com, ''",
            "' HTTPS://Registry.Example.com:5000 ', team/checks, registry.example.com:5000, team/checks",
            "registry.example.com, /team/, registry.example.com, team",
            "registry.example.com, , registry.example.com, ''",
            "docker.io:443, team, docker.io, team",
    })
    void anAddressIsCleaned(String address, String path, String savedAddress, String savedPath) {
        add(registry(address, path)).statusCode(200).body("[0].address", equalTo(savedAddress))
                .body("[0].path", equalTo(savedPath));
    }

    @ParameterizedTest
    @CsvSource({
            "registry.example.com/team, '', registry_address_has_path",
            "https://registry.example.com/team/, '', registry_address_has_path",
            "http://registry.example.com, '', registry_not_https",
            "HTTP://registry.example.com, '', registry_not_https",
            "registry.example.com, /Team/, registry_path_invalid",
            "registry.example.com, a//b, registry_path_invalid",
            "registry.example.com, ../team, registry_path_invalid",
            "docker.io, '', registry_path_required",
            "docker.io:443, /, registry_path_required",
            "'', '', registry_address_invalid",
            "https://, '', registry_address_invalid",
            "registry, '', registry_address_invalid",
            "TEST-user:never-shown@registry.example.com, '', registry_address_invalid",
    })
    void anAddressIsRefusedAndNotRepeated(String address, String path, String reason) throws SQLException {
        add(registry(address, path)).statusCode(400).body("reason", equalTo(reason)).body("size()", equalTo(1));
        test(registry(address, path)).statusCode(400).body("reason", equalTo(reason));
        assertEquals(List.of(), rows("SELECT id FROM image_registry"));
    }

    @Test
    void aLoginNeedsAUserNameAndASecret() {
        add(with(registry(HOST, ""), "username", " ")).statusCode(400)
                .body("reason", equalTo("registry_username_invalid"));
        add(with(registry(HOST, ""), "username", "TEST:robot")).statusCode(400)
                .body("reason", equalTo("registry_username_invalid"));
        add(with(registry(HOST, ""), "secret", " ")).statusCode(400)
                .body("reason", equalTo("registry_secret_required"));
        add("null").statusCode(400).body("reason", equalTo("registry_address_invalid"));
        add("{\"secret\":[\"" + SECRET + "\"]}").statusCode(400);
        read().body("$", hasSize(0));
    }

    @Test
    void aStaleRevisionIs409() throws SQLException {
        String id = added(HOST, "");
        change(id, with(registry(HOST, "first"), "revision", 1)).statusCode(200);

        change(id, with(registry(HOST, "second"), "revision", 1)).statusCode(409)
                .body("reason", equalTo("registry_changed"));
        change(id, registry(HOST, "second")).statusCode(400).body("reason", equalTo("registry_revision_required"));
        assertEquals(List.of("first"), rows("SELECT path_prefix FROM image_registry"));
    }

    /** Without the check of the service in front of it, and without its lock. */
    @Test
    void theUpdateItselfRefusesAnOldRevision() throws SQLException {
        added(HOST, "first");
        ImageRegistryRows.RegistryRow read = table.all().getFirst();

        assertTrue(table.update(read, "TEST-admin"));
        assertFalse(table.update(read, "TEST-other"));
        assertEquals(List.of("TEST-admin"), rows("SELECT updated_by FROM image_registry WHERE revision = 2"));
    }

    /** Somebody saved another login in this row while the question "Delete?" was open. */
    @Test
    void aDeleteNeedsTheRevisionThatWasShown() throws SQLException {
        String id = added(HOST, "old");
        change(id, with(registry(HOST, "new"), "revision", 1)).statusCode(200);

        delete(id, 1).statusCode(409).body("reason", equalTo("registry_changed"));
        given().when().delete(PATH + "/" + id).then().statusCode(400)
                .body("reason", equalTo("registry_revision_required"));
        assertEquals(List.of("new"), rows("SELECT path_prefix FROM image_registry"));

        delete(id, 2).statusCode(200).body("$", hasSize(0));
    }

    /** Without the check of the service in front of it, and without its lock. */
    @Test
    void theDeleteItselfRefusesAnotherRevision() throws SQLException {
        UUID id = UUID.fromString(added(HOST, "team"));

        assertFalse(table.delete(id, 2));
        assertEquals(List.of("team"), rows("SELECT path_prefix FROM image_registry"));
        assertTrue(table.delete(id, 1));
        assertEquals(List.of(), rows("SELECT path_prefix FROM image_registry"));
    }

    @ParameterizedTest
    @CsvSource({"host, TEST/not a host", "path_prefix, /TEST/"})
    void aRowWithAnAddressThatIsNotAcceptedCanBeRepairedAndDeleted(String column, String value) throws SQLException {
        String id = added(HOST, "team");
        String other = added("b.invalid", "");
        String damage = "UPDATE image_registry SET " + column + " = '" + value + "' WHERE id = '" + id + "'";
        sql(damage);

        read().body("$", hasSize(2)).body("find { it.id == '" + id + "' }.secretSet", equalTo(false))
                .body("find { it.id == '" + other + "' }.secretSet", equalTo(true));
        change(id, with(registry(HOST, "team"), "revision", 1)).statusCode(200)
                .body("find { it.id == '" + id + "' }.secretSet", equalTo(true));
        sql(damage);
        delete(id, 2).statusCode(200).body("id", contains(other));
    }

    @Test
    void oneAddressAndPathIsSavedOnce() {
        added("a.invalid", "team");
        String other = added("b.invalid", "team");

        add(registry("A.invalid", "team/")).statusCode(409).body("reason", equalTo("registry_exists"));
        change(other, with(registry("a.invalid", "team"), "revision", 1)).statusCode(409)
                .body("reason", equalTo("registry_exists"));
        add(registry("a.invalid", "other")).statusCode(200).body("$", hasSize(3));
    }

    @Test
    void aRegistryThatIsGoneIs404() {
        String gone = UUID.randomUUID().toString();
        change(gone, with(registry(HOST, ""), "revision", 1)).statusCode(404)
                .body("reason", equalTo("registry_unknown"));
        select(gone).statusCode(404).body("reason", equalTo("registry_unknown"));
        delete(gone, 1).statusCode(404).body("reason", equalTo("registry_unknown"));
    }

    /** The database quotes the row that it refuses, with its address. The check of the log is in the fixture. */
    @Test
    void aFaultOfTheDatabaseIsLoggedWithoutTheAddress() throws SQLException {
        sql("ALTER TABLE image_registry ADD CONSTRAINT test_refuses CHECK (host <> '" + HOST + "')");
        try {
            add(registry(HOST, "")).statusCode(500);
        } finally {
            sql("ALTER TABLE image_registry DROP CONSTRAINT test_refuses");
        }
        assertTrue(logged().stream().anyMatch(line -> line.contains("failed to add an image registry")),
                "the fault is in the log");
    }

    @Test
    void nothingIsPrintedWithItsSecretOrItsAddress() {
        TypedRegistry typed = TypedRegistry.of(HOST, "", "TEST-robot", SECRET);
        String printed = new ImageRegistryResource.RegistryInput(null, HOST, "", "TEST-robot", SECRET, 1L)
                + typed.toString() + new ImageRegistries.Edit(UUID.randomUUID(), 1, typed)
                + new ImageRegistries.Shown(UUID.randomUUID(), HOST, "", "TEST-robot", true, true, 1);

        assertFalse(printed.contains("never-shown"), printed);
        assertFalse(printed.contains(HOST), printed);
        assertFalse(printed.contains("TEST-robot"), printed);
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerIs403OnEveryCall() {
        String one = PATH + "/" + UUID.randomUUID();
        given().when().get(PATH).then().statusCode(403);
        given().contentType("application/json").body("{}").when().post(PATH).then().statusCode(403);
        given().contentType("application/json").body("{}").when().put(one).then().statusCode(403);
        given().when().put(one + "/selected").then().statusCode(403);
        given().when().delete(one).then().statusCode(403);
        given().contentType("application/json").body("{}").when().post(PATH + "/test").then().statusCode(403);
    }
}
