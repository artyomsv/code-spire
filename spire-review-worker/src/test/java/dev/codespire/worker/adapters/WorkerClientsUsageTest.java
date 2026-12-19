package dev.codespire.worker.adapters;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.github.GitHubIssueContextProvider;
import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.context.ContextCredential;
import dev.codespire.contract.port.ContextProvider;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScmCredential;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each GitHub client the review worker builds reports under the account or the context provider it serves. */
class WorkerClientsUsageTest {

    private static final String WORKSPACE = "acme";
    private static final RepoRef REPO = new RepoRef(WORKSPACE, "widgets");
    private static final String REVIEW = "review::" + WORKSPACE + "/widgets#7";
    private static final EncryptionService ENCRYPTION =
            new EncryptionService(EncryptionService.generateKeysetBase64());

    private final ObjectMapper mapper = new ObjectMapper();
    private WireMockServer api;
    private ForgeApiCounters counters;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        api.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("{}")));
        counters = new ForgeApiCounters();
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private List<ForgeApiWindow.Count> counted() {
        return counters.drain(Instant.now()).counts();
    }

    private String host() {
        return "localhost:" + api.port();
    }

    private WorkerScmClients scmClients() {
        WorkerScmClients clients = new WorkerScmClients();
        clients.encryption = ENCRYPTION;
        clients.mapper = mapper;
        clients.forgeApiCounters = counters;
        return clients;
    }

    private FetchDiff fetchDiff(String botAccountId) throws Exception {
        ScmCredential credential = new ScmCredential("github", api.baseUrl(), "bearer", null, "TEST-secret",
                botAccountId, "TEST-bot");
        String cipher = ENCRYPTION.encryptString(mapper.writeValueAsString(credential), ScmCredential.aad(WORKSPACE));
        return new FetchDiff(REVIEW, REPO, 7, "cafe1234", cipher, false);
    }

    private List<ContextProvider> contextProviders(ContextCredential credential) throws Exception {
        WorkerContextClients clients = new WorkerContextClients();
        clients.encryption = ENCRYPTION;
        clients.mapper = mapper;
        clients.codeReferences = new WorkerCodeReferences();
        clients.symbolIndex = new PostgresSymbolIndex();
        clients.symbolIndexEnabled = false;
        clients.forgeApiCounters = counters;
        String cipher = ENCRYPTION.encryptString(mapper.writeValueAsString(List.of(credential)),
                ContextCredential.aad(WORKSPACE));
        return clients.forCommand(new GatherContext(REVIEW, REPO, 7, "cafe1234", Set.of(), cipher, null, null));
    }

    private void readIssue(List<ContextProvider> providers) {
        ContextProvider issues = providers.stream().filter(GitHubIssueContextProvider.class::isInstance)
                .findFirst().orElseThrow(() -> new AssertionError("no GitHub issue provider was built"));
        ContextRequest request = new ContextRequest(REVIEW, REPO, 7, "cafe1234", Set.of("acme/widgets#3"), Set.of(),
                ScmType.GITHUB, null);
        try {
            issues.contribute(request).toCompletableFuture().join();
        } catch (RuntimeException unresolved) {
            // The stub answers every path with an empty object; only the request the provider sent matters here.
        }
    }

    @Test
    void theScmClientCountsUnderTheBotIdOfItsCredential() throws Exception {
        scmClients().forCommand(fetchDiff("TEST-900123")).diff().assertRepoAccessible(REPO);

        List<ForgeApiWindow.Count> counts = counted();
        assertEquals(1, counts.size());
        assertEquals("scm|" + host() + "|TEST-900123", counts.getFirst().source());
    }

    @Test
    void aCredentialWithNoBotIdCountsAsUnidentified() throws Exception {
        scmClients().forCommand(fetchDiff("")).diff().assertRepoAccessible(REPO);

        assertEquals("unidentified|" + host(), counted().getFirst().source());
    }

    @Test
    void theIssueClientCountsUnderItsContextProvider() throws Exception {
        readIssue(contextProviders(new ContextCredential("github-issues", "github", api.baseUrl(), "bearer", null,
                "TEST-secret", null).withProviderId("TEST-provider")));

        List<ForgeApiWindow.Count> counts = counted();
        assertFalse(counts.isEmpty());
        assertTrue(counts.stream().allMatch(count -> count.source().equals("context|" + host() + "|TEST-provider")));
    }

    @Test
    void anIssueCredentialFromAnOlderOrchestratorCountsAsUnidentified() throws Exception {
        readIssue(contextProviders(new ContextCredential("github-issues", "github", api.baseUrl(), "bearer", null,
                "TEST-secret", null)));

        List<ForgeApiWindow.Count> counts = counted();
        assertFalse(counts.isEmpty());
        assertTrue(counts.stream().allMatch(count -> count.source().equals("unidentified|" + host())));
    }
}
