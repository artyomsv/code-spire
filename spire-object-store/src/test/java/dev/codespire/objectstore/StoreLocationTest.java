package dev.codespire.objectstore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoreLocationTest {

    private static final String SIXTY_DIGITS = "123456789012345678901234567890" + "123456789012345678901234567890";

    private static final String ENDPOINT = "https://s3.example.com";

    @ParameterizedTest
    @CsvSource({
            "https://s3.example.com, https://s3.example.com",
            "HTTPS://S3.Example.COM/, https://s3.example.com",
            "https://s3.example.com:443, https://s3.example.com",
            "http://s3.example.com:80/, http://s3.example.com",
            "https://s3.example.com:80, https://s3.example.com:80",
            "https://s3.example.com:9000/, https://s3.example.com:9000",
            "https://s3.example.com/store//, https://s3.example.com/store",
            "http://10.0.0.7:8333, http://10.0.0.7:8333",
    })
    void anAddressHasOneNormalForm(String typed, String normal) {
        assertEquals(normal, new StoreLocation(typed, "", "test-bucket", "", true).endpoint());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", " ", "s3.example.com", "ftp://s3.example.com", "file:///etc", "https://", "https:///path",
            "https://user@s3.example.com", "https://user:TEST-hidden@s3.example.com", "https://@s3.example.com",
            "https://s3.example.com?a=TEST-hidden", "https://s3.example.com#TEST-hidden",
            "https://[::1]", "https://[2001:db8::1]:9000", "https://s3.example.com:0", "https://s3.example.com:65536",
            "https://s3 .example.com", "https://s3_x.example.com", "https://s3..example.com", "https://s3.example.com.",
            "https://-s3.example.com", "https://s3.example.com/a/../b", "https://s3.example.com/a%2Fb",
            "https://s3.example.com//a", "https://s3.example.com/./a", "https://s3.example.com/a b",
    })
    void anAddressThatIsNotPlainIsRefusedAndNotRepeated(String typed) {
        InvalidStoreException refused = assertThrows(InvalidStoreException.class,
                () -> new StoreLocation(typed, "", "test-bucket", "", true));
        assertFalse(refused.getMessage().contains("TEST-hidden"), refused.getMessage());
        assertEquals(null, refused.getCause());
    }

    @Test
    void anAddressOfMoreThan300CharactersIsRefused() {
        String host = "https://s3.example.com/";
        assertDoesNotThrow(() -> new StoreLocation(host + "a".repeat(300 - host.length()), "", "test-bucket", "", true));
        assertThrows(InvalidStoreException.class,
                () -> new StoreLocation(host + "a".repeat(301 - host.length()), "", "test-bucket", "", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "test-bucket", "test.bucket", "0-builds-0", "a" + SIXTY_DIGITS + "12"})
    void aBucketNameAfterTheRulesOfS3IsTaken(String bucket) {
        assertEquals(bucket, new StoreLocation(ENDPOINT, "", bucket, "", true).bucket());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", "ab", "Test-Bucket", "test_bucket", "-test", "test-", ".test", "test.", "te..st", "10.0.0.7", "te/st",
            "a" + SIXTY_DIGITS + "123", "xn--test", "sthree-test",
            "amzn-s3-demo-test", "test-s3alias", "test--ol-s3", "test.mrap", "test--x-s3", "test--table-s3",
    })
    void aBucketNameThatBreaksARuleIsRefused(String bucket) {
        assertThrows(InvalidStoreException.class, () -> new StoreLocation(ENDPOINT, "", bucket, "", true));
    }

    @ParameterizedTest
    @CsvSource(value = {"NULL, ''", "'', ''", "builds, builds", "builds/, builds", "a/b//, a/b", "a.b_c=d-e, a.b_c=d-e"},
            nullValues = "NULL")
    void aPathHasOneNormalForm(String typed, String normal) {
        assertEquals(normal, new StoreLocation(ENDPOINT, "", "test-bucket", typed, true).pathPrefix());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/builds", "../builds", "a/../b", "a..b", "./a", "a/./b", "a//b", "a b", "a?b", "a*", "a#b",
            "a%2Fb", "a\\b", "a${b}"})
    void aPathThatBreaksARuleIsRefused(String typed) {
        assertThrows(InvalidStoreException.class, () -> new StoreLocation(ENDPOINT, "", "test-bucket", typed, true));
    }

    @Test
    void aPathMayHave200Characters() {
        assertDoesNotThrow(() -> new StoreLocation(ENDPOINT, "", "test-bucket", "a".repeat(200), true));
        assertThrows(InvalidStoreException.class,
                () -> new StoreLocation(ENDPOINT, "", "test-bucket", "a".repeat(201), true));
    }

    @Test
    void anEmptyRegionBecomesTheDefaultAndAStrangeOneIsRefused() {
        assertEquals("us-east-1", new StoreLocation(ENDPOINT, " ", "test-bucket", "", true).region());
        assertEquals("us-east-1", new StoreLocation(ENDPOINT, null, "test-bucket", "", true).region());
        assertEquals("eu-north-1", new StoreLocation(ENDPOINT, "eu-north-1", "test-bucket", "", true).region());
        for (String strange : new String[] {"eu north", "eu/north", "-eu", "eu-", "eu.north", "a".repeat(65)}) {
            assertThrows(InvalidStoreException.class,
                    () -> new StoreLocation(ENDPOINT, strange, "test-bucket", "", true), strange);
        }
    }

    @Test
    void anObjectNameHasNoSlashInFrontAlsoWithoutAPath() {
        assertEquals("one", new StoreLocation(ENDPOINT, "", "test-bucket", "", true).objectKey("one"));
        assertEquals("a/b/one", new StoreLocation(ENDPOINT, "", "test-bucket", "a/b/", true).objectKey("one"));
        StoreLocation location = new StoreLocation(ENDPOINT, "", "test-bucket", "", true);
        for (String bad : new String[] {null, "", "/one"}) {
            assertThrows(IllegalArgumentException.class, () -> location.objectKey(bad));
        }
    }

    @Test
    void plainHttpIsTold() {
        assertTrue(new StoreLocation("HTTP://10.0.0.7", "", "test-bucket", "", true).isPlainHttp());
        assertFalse(new StoreLocation(ENDPOINT, "", "test-bucket", "", true).isPlainHttp());
    }
}
