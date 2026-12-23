package dev.codespire.orchestrator.buildstore;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.codespire.objectstore.TestAddresses;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.headRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Test button: what it sends, and that only a named cause comes back. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class BuildStoreTestCallTest extends BuildStoreFixture {

    private WireMockServer server;

    @BeforeEach
    void aStoreThatWorks() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        server.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("spire-test")));
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(404)));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void aStoreThatWorksPassesAndNothingIsSaved() throws SQLException {
        test(ours("TEST/builds")).statusCode(200).body("ok", equalTo(true)).body("cause", nullValue());
        server.verify(1, putRequestedFor(urlPathMatching("/test-bucket/TEST/builds/spire-test-[0-9a-f-]+"))
                .withHeader("Authorization", containing("Credential=" + ACCESS_KEY + "/")));
        server.verify(1, headRequestedFor(urlPathMatching("/test-bucket/TEST/builds/spire-test-[0-9a-f-]+")));
        assertEquals(List.of(), rows("SELECT id FROM build_store"));
        read().body("kind", equalTo("DISK"));
    }

    @ParameterizedTest
    @CsvSource({"403, AccessDenied, access_denied", "404, NoSuchBucket, no_such_bucket",
            "301, PermanentRedirect, region_mismatch", "500, InternalError, other"})
    void aRefusalComesBackAsItsNameOnly(int status, String code, String cause) {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/xml")
                .withBody("<Error><Code>" + code + "</Code><Message>never-shown</Message></Error>")));
        test(ours("")).statusCode(200).body("ok", equalTo(false)).body("cause", equalTo(cause)).body("size()", equalTo(2));
    }

    @Test
    void aStoreThatCannotTellAMissingObjectIsNamed() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(403)));
        test(ours("")).statusCode(200).body("cause", equalTo("cannot_tell_missing"));
    }

    @Test
    void anAddressOfThisMachineIsNotCalled() {
        test(with(ours(""), "endpoint", "http://127.0.0.1:" + server.port())).statusCode(200)
                .body("cause", equalTo("address_refused"));
        server.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void emptyKeysAreTheSavedOnesAtTheSameBucket() {
        save(ours("a")).statusCode(200);
        test(withoutKeys(ours("a"))).statusCode(200).body("ok", equalTo(true));
        test(withoutKeys(ours("b"))).statusCode(200).body("ok", equalTo(true));
        server.verify(2, putRequestedFor(anyUrl())
                .withHeader("Authorization", containing("Credential=" + ACCESS_KEY + "/")));
        test(with(withoutKeys(ours("a")), "bucket", "test-other")).statusCode(400);
        server.verify(2, putRequestedFor(anyUrl()));
    }

    @Test
    void aKnownPathIsTestedWithItsOwnKeys() {
        save(with(ours("a"), "accessKey", "TEST-never-shown-AAAA")).statusCode(200);
        save(with(ours("b"), "accessKey", "TEST-never-shown-BBBB")).statusCode(200);
        test(withoutKeys(ours("a"))).statusCode(200).body("ok", equalTo(true));
        server.verify(1, putRequestedFor(anyUrl()));
        server.verify(1, putRequestedFor(anyUrl())
                .withHeader("Authorization", containing("Credential=TEST-never-shown-AAAA/")));
    }

    /** The page names the saved keys of the revision it read. Typed keys do not depend on it. */
    @Test
    void onlyATestWithSavedKeysNeedsTheCurrentRevision() {
        Map<String, Object> seenBefore = withoutKeys(ours(""));
        save(ours("")).statusCode(200);
        test(seenBefore).statusCode(409);
        server.verify(0, anyRequestedFor(anyUrl()));
        test(with(ours(""), "revision", null)).statusCode(200).body("ok", equalTo(true));
    }

    private Map<String, Object> ours(String path) {
        return with(store("test-bucket", path), "endpoint",
                "http://" + TestAddresses.ofThisMachine() + ":" + server.port());
    }
}
