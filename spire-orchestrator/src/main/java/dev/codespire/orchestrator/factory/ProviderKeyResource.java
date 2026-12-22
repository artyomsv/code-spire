package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.ProviderKeyChecks.KeyProvider;
import dev.codespire.orchestrator.factory.ProviderKeyChecks.StoredKey;
import dev.codespire.orchestrator.factory.ProviderKeys.KeyInput;
import dev.codespire.orchestrator.factory.ProviderKeys.KeyView;
import dev.codespire.orchestrator.factory.ProviderKeys.TestedAt;
import dev.codespire.orchestrator.llm.LlmKeyValidator;
import dev.codespire.orchestrator.llm.LlmProviderConfig;
import dev.codespire.orchestrator.llm.LlmProviderRegistry;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The API keys of one LLM provider: list, add, change and check. Admin only, reads included, as every registry of
 * credentials. Switching a key off or on, deleting it and clearing a refusal are on
 * {@link HarnessCredentialResource}, which seats use too.
 *
 * <p>No response carries a secret: {@link KeyView} has no field for one. A new secret is sent to the vendor before
 * anything is written, so a refused one changes nothing. It goes only to the address the operator saw, and it is stored
 * only for that address.
 */
@Path("/api/llm-providers/{providerId}/keys")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ProviderKeyResource {

    private static final Logger LOG = Logger.getLogger(ProviderKeyResource.class);

    /** {@code harness_credential.label}'s length. */
    private static final int MAX_LABEL = 128;

    /**
     * The largest whole number a browser reads from JSON without rounding (2^53 - 1). A larger budget would come back
     * changed the next time the page saves the key.
     */
    static final long MAX_BUDGET_MILLICENTS = 9_007_199_254_740_991L;

    private static final int LAST_RESET_DAY = 31;

    @Inject
    ProviderKeys keys;

    @Inject
    ProviderKeyChecks checks;

    @Inject
    LlmProviderRegistry providers;

    @Inject
    LlmKeyValidator validator;

    /**
     * What an operator sends. {@code baseUrl} is the provider's address as the operator saw it, and is needed with an
     * {@code apiKey}: somebody else can move the provider while the form is open, and the secret must not follow.
     */
    public record KeyRequest(String label, String apiKey, String baseUrl, Long budgetMillicents,
                             Integer budgetResetDay) {

        KeyInput toKey() {
            return new KeyInput(label, apiKey, budgetMillicents, budgetResetDay);
        }

        @Override
        public String toString() {
            return "KeyRequest[key=" + toKey() + ", baseUrl=" + baseUrl + "]";
        }
    }

    /**
     * What the operator saw: a check sends the secret of this version to this address, and nothing else.
     *
     * @param secretVersion {@link KeyView#secretVersion}. A replaced key keeps its id, so the id does not name a secret
     */
    public record CheckRequest(String baseUrl, Integer secretVersion) {
    }

    /** Result of {@link #check}: a safe {@code detail} on failure, null on success. */
    public record CheckResult(boolean ok, String detail) {
    }

    @GET
    public List<KeyView> list(@PathParam("providerId") String providerId) {
        return keys.list(provider(providerId).id());
    }

    @POST
    public Response add(@PathParam("providerId") String providerId, KeyRequest in) {
        KeyInput wanted = valid(in);
        if (!wanted.hasSecret()) {
            throw badRequest("apiKey is required");
        }
        LlmProviderConfig provider = provider(providerId);
        requireShownAddress(in.baseUrl(), provider.baseUrl());
        validator.ping(provider.type(), provider.baseUrl(), wanted.apiKey());
        KeyView added = refusingConflicts(() -> keys.add(new TestedAt(provider.id(), provider.baseUrl()), wanted))
                .orElseThrow(() -> notFound("No LLM provider " + providerId));
        LOG.infof("API key %s was added to LLM provider %s", added.id(), provider.id());
        return Response.status(Response.Status.CREATED).entity(added).build();
    }

    @PUT
    @Path("/{keyId}")
    public KeyView update(@PathParam("providerId") String providerId, @PathParam("keyId") String keyId,
                          KeyRequest in) {
        KeyInput wanted = valid(in);
        // Before the ping: a wrong id must not send the secret anywhere.
        StoredKey stored = stored(providerId, keyId);
        KeyProvider provider = stored.provider();
        if (wanted.hasSecret()) {
            requireShownAddress(in.baseUrl(), provider.baseUrl());
            validator.ping(provider.type(), provider.baseUrl(), wanted.apiKey());
        }
        TestedAt tested = new TestedAt(provider.id(), provider.baseUrl());
        KeyView updated = refusingConflicts(() -> keys.update(tested, stored.id(), wanted))
                .orElseThrow(() -> notFound("No key " + keyId + " under LLM provider " + providerId));
        LOG.infof("API key %s was changed (%s)", updated.id(), wanted.hasSecret() ? "new secret" : "same secret");
        return updated;
    }

    /**
     * Asks the vendor about the stored key and records the answer. Only a 401 or a 403 is a refusal: an outage or an
     * unexpected status says nothing about the key, so it changes nothing.
     *
     * <p>A check is also how an operator accepts a new address of the provider for this key. So it takes the address and
     * the version of the secret that the operator saw, and with another one it is refused before the secret is even
     * decrypted.
     */
    @POST
    @Path("/{keyId}/check")
    public CheckResult check(@PathParam("providerId") String providerId, @PathParam("keyId") String keyId,
                             CheckRequest in) {
        StoredKey stored = stored(providerId, keyId);
        KeyProvider provider = stored.provider();
        requireShownAddress(in == null ? null : in.baseUrl(), provider.baseUrl());
        requireShownSecret(in.secretVersion(), stored.secretVersion());
        Optional<String> secret = checks.secretOf(stored);
        if (secret.isEmpty()) {
            LOG.warnf("API key %s cannot be decrypted, so it was not checked", stored.id());
            return new CheckResult(false, "The stored key cannot be read. Enter the key again.");
        }
        LlmKeyValidator.CheckOutcome outcome =
                validator.check(provider.type(), provider.baseUrl(), secret.orElseThrow());
        if (outcome.ok()) {
            checks.recordAccepted(stored);
        } else {
            LOG.warnf("API key %s (%s) check failed: %s", stored.id(), provider.type(), outcome.detail());
            if (outcome.isRejected()) {
                checks.recordRefused(stored);
            }
        }
        return new CheckResult(outcome.ok(), outcome.detail());
    }

    /** The input with its text trimmed, or a 400 that names the wrong field. */
    private static KeyInput valid(KeyRequest request) {
        if (request == null || request.label() == null || request.label().isBlank()) {
            throw badRequest("label is required");
        }
        KeyInput in = request.toKey();
        String label = in.label().strip();
        if (label.length() > MAX_LABEL) {
            throw badRequest("label must be at most " + MAX_LABEL + " characters");
        }
        if (in.budgetMillicents() != null && in.budgetMillicents() <= 0) {
            throw badRequest("budgetMillicents must be more than 0; leave it out for no budget");
        }
        if (in.budgetMillicents() != null && in.budgetMillicents() > MAX_BUDGET_MILLICENTS) {
            throw badRequest("budgetMillicents must be at most " + MAX_BUDGET_MILLICENTS);
        }
        if (in.resetDay() < 1 || in.resetDay() > LAST_RESET_DAY) {
            throw badRequest("budgetResetDay must be from 1 to " + LAST_RESET_DAY);
        }
        return new KeyInput(label, in.hasSecret() ? in.apiKey().strip() : null, in.budgetMillicents(), in.resetDay());
    }

    /**
     * Refuses to send a secret to another address than the operator saw. Call it before the secret is sent anywhere.
     * The two are compared as they are: the row holds an address exactly as it was sent, and a read returns it so.
     */
    private static void requireShownAddress(String shown, String current) {
        if (shown == null || shown.isBlank()) {
            throw badRequest("baseUrl is required: send the address of the provider that you want the key"
                    + " to go to");
        }
        if (!shown.equals(current)) {
            throw refusal(Response.Status.CONFLICT, "The address of this provider is not the one you saw, so the key"
                    + " was not sent and nothing was saved. Reload the page and check the address.");
        }
    }

    /** Refuses to send a secret that replaced the one the operator saw: it may belong to another host. */
    private static void requireShownSecret(Integer shown, int current) {
        if (shown == null) {
            throw badRequest("secretVersion is required: send the one that the list of keys shows for this key");
        }
        if (shown != current) {
            throw refusal(Response.Status.CONFLICT, "This key was replaced since the page was read, so it was not sent."
                    + " Reload the page and check again.");
        }
    }

    private LlmProviderConfig provider(String id) {
        return providers.resolveById(uuid(id)).orElseThrow(() -> notFound("No LLM provider " + id));
    }

    private StoredKey stored(String providerId, String keyId) {
        return checks.stored(uuid(providerId), uuid(keyId))
                .orElseThrow(() -> notFound("No key " + keyId + " under LLM provider " + providerId));
    }

    private static <T> T refusingConflicts(Supplier<T> write) {
        try {
            return write.get();
        } catch (HarnessCredentialPool.DuplicateLabelException | ProviderKeys.AddressChangedException conflict) {
            throw refusal(Response.Status.CONFLICT, conflict.getMessage());
        }
    }

    private static UUID uuid(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw badRequest("not an id: " + id);
        }
    }

    private static ClientErrorException badRequest(String message) {
        return refusal(Response.Status.BAD_REQUEST, message);
    }

    private static ClientErrorException notFound(String message) {
        return refusal(Response.Status.NOT_FOUND, message);
    }

    private static ClientErrorException refusal(Response.Status status, String message) {
        return new ClientErrorException(
                Response.status(status).type(MediaType.TEXT_PLAIN).entity(message).build());
    }
}
