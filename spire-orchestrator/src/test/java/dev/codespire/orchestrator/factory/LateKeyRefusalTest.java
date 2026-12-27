package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A run's refusal that arrives after its key got another secret, or was restored, does not take the key out again. */
@QuarkusTest
class LateKeyRefusalTest extends RunKeyFixture {

    /** A run's refusal can arrive after an operator replaced the secret, and is then about the old one. */
    @Test
    void aRefusalOfAReplacedSecretDoesNotMarkTheNewOne() {
        UUID key = member("replaced");
        String onTheOldSecret = runOn(key);
        sql("UPDATE factory_run SET started_at = now() - interval '1 hour' WHERE run_id = '" + onTheOldSecret + "'");
        sql("UPDATE harness_credential SET key_changed_at = now() - interval '1 minute' WHERE id = '" + key + "'");

        feedback.reactTo(refused(onTheOldSecret));
        assertNull(view(key).rejectedAt());

        String onTheNewSecret = runOn(key);
        feedback.reactTo(refused(onTheNewSecret));
        assertTrue(view(key).rejectedAt() != null, "a run that started on the new secret still marks it");
    }

    /**
     * A dispatch reads the key a moment before it writes its run. A secret replaced in between makes the run look
     * younger than the new secret, although it carries the old one.
     */
    @Test
    void aRunWrittenAfterItsSecretWasReplacedStillCarriesTheOldOne() {
        UUID key = member("replaced-in-dispatch");
        HarnessCredentialPool.PoolMember old = chosenMember();
        sql("UPDATE harness_credential SET api_key = (SELECT api_key || 'TEST' FROM harness_credential WHERE id = '"
                + key + "'), key_changed_at = now() - interval '1 second' WHERE id = '" + key + "'");
        String onTheOldSecret = runOn(old);

        feedback.reactTo(refused(onTheOldSecret));
        assertNull(view(key).rejectedAt(), "the new secret was not refused");

        String onTheNewSecret = runOn(new HarnessCredentialPool.PoolMember(key, "TEST", "openai", "", "TEST",
                old.secretVersion() + 1));
        feedback.reactTo(refused(onTheNewSecret));
        assertTrue(view(key).rejectedAt() != null);
    }

    /** The key was restored since, so the same message again says nothing new. Another run's refusal does. */
    @Test
    void aRedeliveredRefusalDoesNotTakeARestoredKeyOutAgain() {
        UUID key = member("restored");
        String runId = runOn(chosenMember());
        feedback.reactTo(refused(runId));
        assertTrue(pool.clearRejection(key), "the first delivery marked it");

        feedback.reactTo(refused(runId));
        assertNull(view(key).rejectedAt());

        feedback.reactTo(refused(runOn(chosenMember())));
        assertTrue(view(key).rejectedAt() != null, "a later run's refusal is news");
    }

    /** A run recorded as every dispatch records it: with the version of the secret it was given. */
    private String runOn(HarnessCredentialPool.PoolMember given) {
        String runId = "run::github:TEST-acme/app:cred-" + UUID.randomUUID() + ":1";
        assertTrue(projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-RUN-MODEL", "main",
                "abc1234", "spire/x", "spire-bot", given.id()).withCredentialVersion(given.secretVersion()), null, null));
        return runId;
    }

    private static RunResult refused(String runId) {
        return new RunResult.RunFailed(runId, "CREDENTIAL_REJECTED", "the provider refused the key", false, null,
                java.util.List.of());
    }
}
