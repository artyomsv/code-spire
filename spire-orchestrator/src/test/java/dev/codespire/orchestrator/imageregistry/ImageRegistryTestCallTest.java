package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.ImageStoreFault;
import dev.codespire.imagestore.RegistryLogin;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Test button: which login it tries, and that only a named cause comes back. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ImageRegistryTestCallTest extends ImageRegistryFixture {

    private final List<String> tried = Collections.synchronizedList(new ArrayList<>());

    /** In place of a registry, because the real client takes only one with a public certificate. */
    private void everyTestEndsWith(ImageStoreFault faultOrNull) {
        QuarkusMock.installMockForType(new ImageRegistryTestCall() {
            @Override
            Optional<ImageStoreFault> run(RegistryLogin login) {
                tried.add(login.address().host() + "|" + login.address().pathPrefix() + "|" + login.username() + "|"
                        + login.secret() + "|in a transaction: " + QuarkusTransaction.isActive());
                return Optional.ofNullable(faultOrNull);
            }
        }, ImageRegistryTestCall.class);
    }

    @Test
    void typedValuesAreTriedAndNothingIsSaved() throws SQLException {
        everyTestEndsWith(null);

        test(registry(HOST, "team")).statusCode(200).body("ok", equalTo(true)).body("cause", nullValue());

        assertEquals(List.of(HOST + "|team|TEST-robot|" + SECRET + "|in a transaction: false"), tried);
        assertEquals(List.of(), rows("SELECT id FROM image_registry"));
    }

    @Test
    void anEmptySecretIsTheSavedOneOfItsRow() {
        everyTestEndsWith(null);
        String id = added(HOST, "team");

        test(with(with(registry("https://" + HOST, "team"), "secret", ""), "id", id)).statusCode(200)
                .body("ok", equalTo(true));

        assertEquals(List.of(HOST + "|team|TEST-robot|" + SECRET + "|in a transaction: false"), tried);
    }

    @ParameterizedTest
    @CsvSource({"address, other.invalid", "path, other", "username, TEST-other"})
    void aSavedSecretIsNotTriedWithAnotherHostPathOrUser(String field, String value) {
        everyTestEndsWith(null);
        String id = added(HOST, "team");

        test(with(with(with(registry(HOST, "team"), "secret", null), "id", id), field, value)).statusCode(400)
                .body("reason", equalTo("registry_secret_required"));

        assertEquals(List.of(), tried);
    }

    /** The table says this address now, so only the encryption knows that the secret was saved for another one. */
    @Test
    void aSavedSecretIsNotTriedAtAnAddressThatWasChangedInTheTable() throws SQLException {
        everyTestEndsWith(null);
        String id = added(HOST, "team");
        sql("UPDATE image_registry SET host = 'moved.invalid'");

        test(with(with(registry("moved.invalid", "team"), "secret", ""), "id", id)).statusCode(400)
                .body("reason", equalTo("registry_secret_required"));

        assertEquals(List.of(), tried);
    }

    @Test
    void anEmptySecretNeedsARow() {
        everyTestEndsWith(null);
        added(HOST, "team");

        test(with(registry(HOST, "team"), "secret", "")).statusCode(400)
                .body("reason", equalTo("registry_secret_required"));
        test(with(with(registry(HOST, "team"), "secret", ""), "id", UUID.randomUUID().toString())).statusCode(404)
                .body("reason", equalTo("registry_unknown"));

        assertEquals(List.of(), tried);
    }

    @Test
    void aFaultComesBackAsItsNameOnly() {
        everyTestEndsWith(ImageStoreFault.REFUSED_LOGIN);

        test(registry(HOST, "")).statusCode(200).body("ok", equalTo(false)).body("cause", equalTo("refused_login"))
                .body("size()", equalTo(2));
    }

    /** The real client. It connects to none of these, so the test needs no server. */
    @ParameterizedTest
    @ValueSource(strings = {"localhost:5000", "127.0.0.1:5000", "169.254.169.254"})
    void anAddressOfThisMachineIsNotCalled(String address) {
        test(registry(address, "")).statusCode(200).body("ok", equalTo(false))
                .body("cause", equalTo("forbidden_address"));
    }
}
