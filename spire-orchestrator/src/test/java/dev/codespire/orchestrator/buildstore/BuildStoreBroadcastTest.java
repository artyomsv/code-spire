package dev.codespire.orchestrator.buildstore;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.SealedBuildStore;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the run workers are told of the build stores, and deleting an earlier place. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class BuildStoreBroadcastTest extends BuildStoreFixture {

    @Inject
    SealedBuildStores stores;

    @Inject
    ObjectMapper mapper;

    private final AtomicInteger sent = new AtomicInteger();

    @BeforeEach
    void countWhatIsSent() {
        QuarkusMock.installMockForType(new BuildStoreBroadcast() {
            @Override
            public void send() {
                // Another connection sees only what is committed.
                sent.addAndGet(BuildStoreBroadcastTest.this.stores.current().stores().size() + 100);
            }
        }, BuildStoreBroadcast.class);
    }

    private String idOf(String path) throws SQLException {
        return rows("SELECT id FROM build_store WHERE deleted_at IS NULL AND path_prefix = '" + path + "'").getFirst();
    }

    private io.restassured.response.ValidatableResponse delete(String id) {
        return answered(given().when().delete(PATH + "/" + id).then());
    }

    private BuildStoreConnection opened(SealedBuildStore sealed) throws IOException {
        return mapper.readValue(encryption.decryptString(sealed.connection(), SealedBuildStore.aadForList(sealed.id())),
                BuildStoreConnection.class);
    }

    @Test
    void theListHasTheRetiredStoresTooWithTheirOwnKeysAndRevision() throws Exception {
        save(with(store("test-bucket", "a"), "accessKey", "TEST-never-shown-AAAA")).statusCode(200);
        save(store("test-other", "b")).statusCode(200);
        save(with(store("test-other", "b"), "region", "eu-north-1")).statusCode(200);

        List<SealedBuildStore> listed = stores.current().stores();

        assertEquals(2, listed.size());
        BuildStoreConnection retired = opened(listed.get(0));
        assertEquals("a", retired.pathPrefix());
        assertEquals("TEST-never-shown-AAAA", retired.accessKey());
        assertEquals(SECRET_KEY, retired.secretKey());
        BuildStoreConnection selected = opened(listed.get(1));
        assertEquals("eu-north-1", selected.region());
        assertEquals(2, selected.revision());
        assertEquals(2, listed.get(1).revision());
        assertEquals(listed.get(1).id(), selected.id());
        assertFalse(mapper.writeValueAsString(stores.current()).contains("never-shown"), "a key is readable in the message");
    }

    /** It is neither sent nor named as deleted: a run worker keeps the keys that it has. */
    @Test
    void aStoreWhoseKeysCannotBeReadIsNotNamedAtAll() throws Exception {
        save(store("test-bucket", "")).statusCode(200);
        sql("UPDATE build_store SET secret_key_enc = access_key_enc");

        assertEquals(new BuildStoresCurrent(List.of(), List.of()), stores.current());
    }

    @Test
    void eachChangeIsSentAfterItIsSavedAndNothingElseIs() throws Exception {
        save(store("test-bucket", "a")).statusCode(200);
        assertEquals(101, sent.get(), "the list was read before the commit");
        save(with(store("test-bucket", "a"), "revision", 1_000_000)).statusCode(409);
        assertEquals(101, sent.get());
        save(disk()).statusCode(200);
        assertEquals(202, sent.get());
        delete(idOf("a")).statusCode(200);
        assertEquals(302, sent.get());
        delete(UUID.randomUUID().toString()).statusCode(404);
        assertEquals(302, sent.get());
    }

    @Test
    void aFailedSendDoesNotUndoTheSave() {
        BuildStoreBroadcast broken = new BuildStoreBroadcast();
        broken.stores = new SealedBuildStores() {
            @Override
            BuildStoresCurrent current() {
                throw new IllegalStateException("TEST-broken");
            }
        };
        assertDoesNotThrow(broken::send);
    }

    @Test
    void aLongListIsSentInParts() {
        List<SealedBuildStore> many = IntStream.range(0, BuildStoreBroadcast.STORES_IN_ONE + 1)
                .mapToObj(number -> new SealedBuildStore(new UUID(0, number), 1, "TEST-sealed")).toList();
        List<UUID> gone = IntStream.range(0, BuildStoreBroadcast.DELETED_IN_ONE + 1)
                .mapToObj(number -> new UUID(1, number)).toList();

        List<BuildStoresCurrent> parts = BuildStoreBroadcast.parts(new BuildStoresCurrent(many, gone));

        assertEquals(List.of(BuildStoreBroadcast.STORES_IN_ONE, 1, 0, 0), parts.stream().map(part -> part.stores().size()).toList());
        assertEquals(List.of(0, 0, BuildStoreBroadcast.DELETED_IN_ONE, 1), parts.stream().map(part -> part.deleted().size()).toList());
        assertEquals(many, parts.stream().flatMap(part -> part.stores().stream()).toList());
        assertEquals(gone, parts.stream().flatMap(part -> part.deleted().stream()).toList());
        assertEquals(List.of(), BuildStoreBroadcast.parts(new BuildStoresCurrent(List.of(), List.of())));
    }

    /** Its keys are gone. A page that still shows it would else use the keys of the selected place for it. */
    @Test
    void aPageThatWasReadBeforeADeleteIsRefused() throws Exception {
        save(store("test-bucket", "a")).statusCode(200);
        String id = idOf("a");
        save(store("test-bucket", "b")).statusCode(200);
        Map<String, Object> read = withoutKeys(store("test-bucket", "a"));
        delete(id).statusCode(200).body("revision", equalTo((Integer) read.get("revision") + 1));

        save(read).statusCode(409);
        test(read).statusCode(409);
    }

    @Test
    void theRecordNamesItsType() throws IOException {
        byte[] record = new BuildStoreNoticeSerializer().serialize("TEST", new BuildStoresCurrent(List.of(), List.of()));
        assertTrue(mapper.readTree(record).hasNonNull("type"), new String(record, StandardCharsets.UTF_8));
    }

    @Test
    void aDeletedPlaceLosesItsKeysAndStaysKnownById() throws Exception {
        save(store("test-bucket", "a")).statusCode(200);
        String id = idOf("a");
        save(disk()).statusCode(200).body("earlier[0].id", equalTo(id)).body("earlier[0].waitingBuilds", equalTo(0));

        delete(id).statusCode(200).body("kind", equalTo("DISK")).body("earlier.size()", equalTo(0));

        assertEquals(List.of(id + "|t|t"),
                rows("SELECT id, access_key_enc IS NULL AND secret_key_enc IS NULL, deleted_at IS NOT NULL FROM build_store"));
        assertEquals(new BuildStoresCurrent(List.of(), List.of(UUID.fromString(id))), stores.current());
        read().body("earlier.size()", equalTo(0));
        delete(id).statusCode(404);
    }

    @Test
    void theSelectedPlaceIsNotDeleted() throws Exception {
        save(store("test-bucket", "a")).statusCode(200);
        delete(idOf("a")).statusCode(409).body(containsString("is selected"));
        read().body("secretSet", equalTo(true));
    }

    /** Its keys are gone, so it needs new ones, and it gets a new id: a run worker forgot the old one. */
    @Test
    void aDeletedPlaceThatComesBackIsANewOne() throws Exception {
        save(store("test-bucket", "a")).statusCode(200);
        String first = idOf("a");
        save(disk()).statusCode(200);
        delete(first).statusCode(200);

        save(withoutKeys(store("test-bucket", "a"))).statusCode(400).body(containsString("Enter both keys"));
        save(store("test-bucket", "a")).statusCode(200);

        assertFalse(first.equals(idOf("a")));
        assertEquals(List.of(UUID.fromString(first)), stores.current().deleted());
    }
}
