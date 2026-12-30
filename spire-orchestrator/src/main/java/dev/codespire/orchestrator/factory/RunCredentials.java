package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.MachineAccountCredential;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Wraps the machine account's push token and model key in their own Tink envelopes on
 * {@code cs.run-commands}. The orchestrator encrypts {@code dlq_entry.payload} at rest, but
 * {@code GET /api/dlq} returns the decrypted message to administrators. The inner envelopes
 * keep both credentials encrypted during inspection. They use the same keyset and shape as
 * {@code WorkerCredentials.pack} on the review path (ADR-015). The AAD binds each ciphertext to its run and its purpose, so a value cannot
 * be replayed under another run id or swapped between the two slots.
 */
@ApplicationScoped
public class RunCredentials {

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** The machine account's login rides inside the envelope with its token; the worker never guesses it. */
    public String packScm(String runId, String username, String secret) {
        try {
            String json = mapper.writeValueAsString(new MachineAccountCredential(username, secret));
            return encryption.encryptString(json, RunCommand.scmCredentialAad(runId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to pack the machine-account credential for " + runId, e);
        }
    }

    /** Null in, null out: a harness with no credential carries none, and the worker treats null as absent. */
    public String packHarness(String runId, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        return encryption.encryptString(apiKey, RunCommand.harnessCredentialAad(runId));
    }
}
