package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.StoreKeys;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading and saving the setting: which row a save writes, and which keys it uses. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class BuildStoreResourceTest extends BuildStoreFixture {

    private static final String PLACES =
            "SELECT bucket, path_prefix, revision, retired_at IS NULL FROM build_store ORDER BY bucket, path_prefix";

    private static final String KEYS = "SELECT id, access_key_enc, secret_key_enc FROM build_store WHERE path_prefix = ";

    @Test
    void diskIsTheDefault() {
        read().body("kind", equalTo("DISK")).body("endpoint", nullValue()).body("secretSet", equalTo(false))
                .body("earlier.size()", equalTo(0));
    }

    @Test
    void aSavedStoreIsShownInItsNormalFormWithoutItsKeys() {
        Map<String, Object> input = with(store("test-bucket", "TEST/builds/"), "endpoint", "HTTPS://Store.INVALID:443/");
        int before = revision();
        save(input).statusCode(200).body("revision", equalTo(before + 1));
        read().body("kind", equalTo("S3")).body("endpoint", equalTo(ENDPOINT)).body("region", equalTo("us-east-1"))
                .body("bucket", equalTo("test-bucket")).body("path", equalTo("TEST/builds"))
                .body("pathStyle", equalTo(true)).body("accessKeyEnd", equalTo("WXYZ")).body("secretSet", equalTo(true))
                .body("earlier.size()", equalTo(0)).body("revision", equalTo(before + 1));
    }

    @Test
    void aShortAccessKeyIsNotShownInPart() {
        save(with(store("test-bucket", ""), "accessKey", "TEST-ab")).statusCode(200).body("accessKeyEnd", nullValue())
                .body("secretSet", equalTo(true));
    }

    @Test
    void theTableHoldsNoReadableKeyAndACiphertextOpensOnlyInItsRow() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        String all = rows("SELECT s::text FROM build_store s").getFirst();
        assertFalse(all.contains("never-shown"), "a key is readable in the table");
        String[] row = rows(KEYS + "''").getFirst().split("\\|");
        assertEquals(ACCESS_KEY, encryption.decryptString(row[1], "build-store:" + row[0] + ":access-key"));
        assertEquals(SECRET_KEY, encryption.decryptString(row[2], "build-store:" + row[0] + ":secret-key"));
    }

    @Test
    void aNewPlaceAddsARowAndRetiresTheOneBeforeWithItsKeys() throws SQLException {
        save(store("test-bucket", "a")).statusCode(200);
        String keysOfTheFirst = rows(KEYS + "'a'").getFirst();
        save(store("test-other", "a")).statusCode(200).body("earlier.size()", equalTo(1));
        assertEquals(List.of("test-bucket|a|1|f", "test-other|a|1|t"), rows(PLACES));
        assertEquals(keysOfTheFirst, rows(KEYS + "'a' AND bucket = 'test-bucket'").getFirst());
    }

    @Test
    void aPlaceThatComesBackUsesItsOldRowAndItsOldKeys() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        String first = rows("SELECT id FROM build_store").getFirst();
        save(with(store("test-other", ""), "accessKey", "TEST-other-never-shown")).statusCode(200);
        save(withoutKeys(store("test-bucket", ""))).statusCode(200).body("accessKeyEnd", equalTo("WXYZ"))
                .body("earlier.size()", equalTo(1));
        assertEquals(List.of("test-bucket||2|t", "test-other||1|f"), rows(PLACES));
        assertEquals(first, rows("SELECT selected_id FROM build_store_selection").getFirst());
    }

    @Test
    void diskRetiresTheStoreAndKeepsIt() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        save(disk()).statusCode(200).body("kind", equalTo("DISK")).body("earlier.size()", equalTo(1))
                .body("bucket", nullValue()).body("accessKeyEnd", nullValue());
        assertEquals(List.of("test-bucket||1|f"), rows(PLACES));
        save(withoutKeys(store("test-bucket", ""))).statusCode(200).body("kind", equalTo("S3"));
        assertEquals(List.of("test-bucket||2|t"), rows(PLACES));
    }

    @Test
    void theSamePlaceWithNewValuesChangesItsRow() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        Map<String, Object> input = withoutKeys(store("test-bucket", ""));
        save(with(input, "region", "eu-north-1")).statusCode(200).body("region", equalTo("eu-north-1"))
                .body("accessKeyEnd", equalTo("WXYZ")).body("earlier.size()", equalTo(0));
        assertEquals(List.of("test-bucket||2|t"), rows(PLACES));
        save(with(with(store("test-bucket", ""), "accessKey", "TEST-new-never-shown-1234"), "pathStyle", false))
                .statusCode(200).body("pathStyle", equalTo(false)).body("accessKeyEnd", equalTo("1234"));
        assertEquals(List.of("test-bucket||3|t"), rows(PLACES));
    }

    @Test
    void anotherPathTakesTheSavedKeysAndEncryptsThemForItsOwnRow() throws SQLException {
        save(store("test-bucket", "a")).statusCode(200);
        save(withoutKeys(store("test-bucket", "b"))).statusCode(200).body("accessKeyEnd", equalTo("WXYZ"));
        String[] old = rows(KEYS + "'a'").getFirst().split("\\|");
        String[] added = rows(KEYS + "'b'").getFirst().split("\\|");
        assertNotEquals(old[0], added[0]);
        assertEquals(SECRET_KEY, encryption.decryptString(added[2], "build-store:" + added[0] + ":secret-key"));
    }

    @ParameterizedTest
    @CsvSource({"endpoint, https://elsewhere.invalid", "endpoint, http://store.invalid", "bucket, test-other",
            "pathStyle, false"})
    void aSavedKeyIsNotUsedForAnotherHostOrBucket(String field, String value) throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        save(with(withoutKeys(store("test-bucket", "")), field, value)).statusCode(400)
                .body(containsString("Enter both keys"));
        save(with(withoutKeys(store("test-bucket", "b")), field, value)).statusCode(400);
        test(with(withoutKeys(store("test-bucket", "")), field, value)).statusCode(400)
                .body(containsString("Enter both keys"));
        assertEquals(List.of("test-bucket||1|t"), rows(PLACES));
    }

    /** The keys of the selected place would work too, and would replace the old ones. */
    @Test
    void aKnownPathUsesItsOwnKeysAndNotThoseOfTheSelectedPath() {
        save(with(store("test-bucket", "a"), "accessKey", "TEST-never-shown-AAAA")).statusCode(200);
        save(with(store("test-bucket", "b"), "accessKey", "TEST-never-shown-BBBB")).statusCode(200)
                .body("accessKeyEnd", equalTo("BBBB")).body("earlier.path", equalTo(List.of("a")))
                .body("earlier.accessKeyEnd", equalTo(List.of("AAAA")));
        save(withoutKeys(store("test-bucket", "a"))).statusCode(200).body("accessKeyEnd", equalTo("AAAA"))
                .body("earlier.accessKeyEnd", equalTo(List.of("BBBB")));
    }

    /** It is known, so it does not borrow the keys that the selected place has for this path style. */
    @Test
    void aKnownPathWithAnotherPathStyleNeedsNewKeys() {
        save(with(store("test-bucket", "a"), "pathStyle", false)).statusCode(200);
        save(store("test-bucket", "b")).statusCode(200).body("earlier.pathStyle", equalTo(List.of(false)));
        save(withoutKeys(store("test-bucket", "a"))).statusCode(400).body(containsString("Enter both keys"));
    }

    @Test
    void anEarlierPlaceIsShownWithoutItsKeys() {
        save(store("test-bucket", "a")).statusCode(200);
        save(with(store("test-other", ""), "accessKey", "TEST-ab")).statusCode(200)
                .body("earlier[0].endpoint", equalTo(ENDPOINT)).body("earlier[0].bucket", equalTo("test-bucket"))
                .body("earlier[0].path", equalTo("a")).body("earlier[0].pathStyle", equalTo(true))
                .body("earlier[0].accessKeyEnd", equalTo("WXYZ")).body("earlier[0].secretSet", equalTo(true));
        save(disk()).statusCode(200).body("earlier.size()", equalTo(2)).body("earlier[1].accessKeyEnd", nullValue());
    }

    /** Only the selected place lends its keys to another path: a retired one lends them to nobody. */
    @Test
    void aRetiredPlaceDoesNotLendItsKeys() {
        save(store("test-bucket", "a")).statusCode(200);
        save(disk()).statusCode(200);
        save(withoutKeys(store("test-bucket", "b"))).statusCode(400).body(containsString("Enter both keys"));
    }

    @Test
    void theFirstStoreNeedsKeysAndOneKeyAloneIsRefused() {
        save(withoutKeys(store("test-bucket", ""))).statusCode(400).body(containsString("Enter both keys"));
        save(with(store("test-bucket", ""), "secretKey", " ")).statusCode(400).body(containsString("both keys"));
        save(with(store("test-bucket", ""), "accessKey", null)).statusCode(400).body(containsString("both keys"));
        read().body("kind", equalTo("DISK"));
    }

    @Test
    void keysThatCannotBeReadAreAskedForAgain() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        sql("UPDATE build_store SET secret_key_enc = access_key_enc || 'AAAA'");
        read().body("kind", equalTo("S3")).body("secretSet", equalTo(false)).body("accessKeyEnd", nullValue());
        save(withoutKeys(store("test-bucket", ""))).statusCode(400).body(containsString("cannot be read"));
        save(store("test-bucket", "")).statusCode(200).body("secretSet", equalTo(true));
    }

    /** A secret key in the other column would be shown in part, and sent in full as the name of the key. */
    @Test
    void aKeyThatWasMovedToTheOtherColumnIsNotRead() throws SQLException {
        save(store("test-bucket", "")).statusCode(200);
        sql("UPDATE build_store SET access_key_enc = secret_key_enc");
        read().body("secretSet", equalTo(false)).body("accessKeyEnd", nullValue());
        test(withoutKeys(store("test-bucket", ""))).statusCode(400).body(containsString("cannot be read"));
        save(store("test-bucket", "")).statusCode(200);
        sql("UPDATE build_store SET secret_key_enc = access_key_enc");
        read().body("secretSet", equalTo(false)).body("accessKeyEnd", nullValue());
    }

    @Test
    void anOldRevisionIsRefusedAlsoWhileDiskIsSelected() throws SQLException {
        Map<String, Object> seenOnDisk = store("test-bucket", "");
        Map<String, Object> diskSeenOnDisk = disk();
        save(diskSeenOnDisk).statusCode(200);
        save(seenOnDisk).statusCode(409).body(containsString("Nothing was saved"));
        save(diskSeenOnDisk).statusCode(409);
        assertEquals(List.of(), rows(PLACES));

        Map<String, Object> seen = store("test-other", "");
        save(store("test-bucket", "")).statusCode(200);
        save(seen).statusCode(409);
        assertEquals(List.of("test-bucket||1|t"), rows(PLACES));
    }

    @Test
    void ofTwoSavesAtOnceOneIsRefused() throws Exception {
        Map<String, Object> one = store("test-bucket", "");
        Map<String, Object> other = store("test-other", "");
        try (ExecutorService admins = Executors.newFixedThreadPool(2)) {
            List<Callable<Integer>> saves = List.of(() -> save(one).extract().statusCode(),
                    () -> save(other).extract().statusCode());
            int sum = 0;
            for (Future<Integer> answer : admins.invokeAll(saves)) {
                sum += answer.get();
            }
            assertEquals(200 + 409, sum);
        }
        assertEquals(1, rows(PLACES).size());
    }

    @ParameterizedTest
    @CsvSource({
            "endpoint, https://user:never-shown@store.invalid", "endpoint, https://store.invalid?never-shown",
            "endpoint, ftp://store.invalid", "endpoint, 'https://[::1]'", "endpoint, ''",
            "endpoint, https://127.0.0.1:9000", "endpoint, http://169.254.169.254", "endpoint, http://192.0.2.10",
            "bucket, Test_Bucket", "bucket, 10.0.0.7", "path, /a", "path, a/../b", "region, eu north",
            "accessKey, never-shown with space", "kind, NEITHER-never-shown",
    })
    void aValueThatBreaksARuleIsRefusedAndNotRepeated(String field, String value) throws SQLException {
        save(with(store("test-bucket", ""), field, value)).statusCode(400);
        assertEquals(List.of(), rows(PLACES));
    }

    @Test
    void theTestRefusesTheSameValues() {
        test(with(store("test-bucket", ""), "endpoint", "https://user:never-shown@store.invalid")).statusCode(400);
        test(with(store("test-bucket", ""), "bucket", "Test_Bucket")).statusCode(400);
        test(with(store("test-bucket", ""), "path", "/a")).statusCode(400);
        test(with(store("test-bucket", ""), "secretKey", "")).statusCode(400);
        test(disk()).statusCode(400);
    }

    @Test
    void aBodyThatMissesAPartIsRefused() {
        save(with(store("test-bucket", ""), "revision", null)).statusCode(400).body(containsString("revision"));
        save(with(store("test-bucket", ""), "pathStyle", null)).statusCode(400).body(containsString("pathStyle"));
        test(with(withoutKeys(store("test-bucket", "")), "revision", null)).statusCode(400)
                .body(containsString("revision"));
        save("null").statusCode(400);
        test("null").statusCode(400);
        save("{\"secretKey\":[\"" + SECRET_KEY + "\"]}").statusCode(400);
        save("{\"secretKey\":" + SECRET_KEY + "}").statusCode(400);
    }

    @Test
    void nothingIsPrintedWithItsKeys() {
        String printed = new BuildStoreResource.BuildStoreInput("S3", ENDPOINT, "", "test-bucket", "", true, ACCESS_KEY,
                SECRET_KEY, 1).toString() + new BuildStoreSettings.ShownPlace(UUID.randomUUID(), null, ACCESS_KEY)
                + new BuildStoreSettings.StoreRequest(1, null, new StoreKeys(ACCESS_KEY, SECRET_KEY));
        assertFalse(printed.contains("never-shown"), printed);
    }

    /** The check of the log in every test here sees what a logger prints, not only the first line of a failure. */
    @Test
    void theLogCheckSeesTheCausesOfAFailure() {
        IllegalStateException failure = new IllegalStateException("outer", new IllegalStateException("TEST-cause"));
        failure.addSuppressed(new IllegalStateException("TEST-suppressed"));
        assertTrue(printed(failure).contains("TEST-cause"));
        assertTrue(printed(failure).contains("TEST-suppressed"));
    }

    @Test
    void aSaveIsInTheLogWithoutItsPlace() {
        save(store("test-bucket", "")).statusCode(200);
        assertTrue(logged().stream().anyMatch(line -> line.startsWith("Selected build store ") && line.endsWith("still kept on disk")));
        assertFalse(logged().stream().anyMatch(line -> line.contains("store.invalid")));
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerMayNeitherReadNorSaveNorTest() {
        given().when().get(PATH).then().statusCode(403);
        given().contentType("application/json").body("{}").when().put(PATH).then().statusCode(403);
        given().contentType("application/json").body("{}").when().post(PATH + "/test").then().statusCode(403);
    }
}
