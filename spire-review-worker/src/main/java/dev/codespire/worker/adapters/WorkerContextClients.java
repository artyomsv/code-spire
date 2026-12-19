package dev.codespire.worker.adapters;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.context.ContextCredential;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.ContextProvider;
import dev.codespire.context.code.CodeContextConfig;
import dev.codespire.context.code.CodeContextProvider;
import dev.codespire.context.code.GitHubSourceFileReader;
import dev.codespire.context.code.GitLabSourceFileReader;
import dev.codespire.context.code.SourceFileReader;
import dev.codespire.context.confluence.ConfluenceConfig;
import dev.codespire.context.confluence.ConfluenceContextProvider;
import dev.codespire.context.confluence.ConfluenceLinks;
import dev.codespire.context.github.GitHubIssueConfig;
import dev.codespire.context.github.GitHubIssueContextProvider;
import dev.codespire.context.github.GitHubIssueRefs;
import dev.codespire.context.gitlab.GitLabIssueConfig;
import dev.codespire.context.gitlab.GitLabIssueContextProvider;
import dev.codespire.context.gitlab.GitLabIssueRefs;
import dev.codespire.context.jira.JiraConfig;
import dev.codespire.context.jira.JiraContextProvider;
import dev.codespire.context.jira.JiraTicketKeys;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;

/**
 * Per-command context-provider factory — the context analog of
 * {@link WorkerScmClients}. The credential rides each {@code GatherContext} as
 * opaque, KEK-encrypted ciphertext ({@code ActionCommand.contextCredential}) that
 * the orchestrator packed from the context-provider registry; the worker decrypts
 * it and builds a per-command provider, so one worker serves many workspaces.
 *
 * <p>Unlike SCM, context is OPTIONAL: no credential means no external source
 * configured, so this returns an empty provider list and the aggregator assembles
 * an empty context (the review still runs, just without ticket context). The
 * command carries EVERY enabled provider's credential, so the aggregator can match
 * a PR's references against all of them. Credential-less providers (repo rules,
 * RAG, memory) can later be {@code @All} CDI-injected here and merged in.
 */
@ApplicationScoped
public class WorkerContextClients {

    private static final com.fasterxml.jackson.core.type.TypeReference<List<ContextCredential>> CRED_LIST =
            new com.fasterxml.jackson.core.type.TypeReference<>() {
            };

    @Inject
    EncryptionService encryption;

    /** Where every GitHub context client built here reports its requests; null in a test built by hand. */
    @Inject
    dev.codespire.http.usage.ForgeApiCounters forgeApiCounters;

    @Inject
    ObjectMapper mapper;

    /** The languages the {@code code} provider resolves imports for — see {@link WorkerCodeReferences#all()}. */
    @Inject
    WorkerCodeReferences codeReferences;

    /**
     * Rung 2 (ADR-026 §7). Injected here rather than constructed by the provider because the schema is
     * worker-owned and ADR-021 forbids the Apache-2.0 provider module depending on this one — the same
     * arrangement as {@code BlobStore}.
     */
    @Inject
    PostgresSymbolIndex symbolIndex;

    /**
     * Turns rung 2 off without turning code context off.
     *
     * <p>This is the feature's first persistent store, it is unencrypted by necessity, and ADR-026
     * records it as shipping without its evidence gate cleared — so an operator needs a lever short
     * of redeploying. Off passes a null index, which is rung 1 exactly and already tested.
     */
    @ConfigProperty(name = "spire.symbol-index.enabled", defaultValue = "true")
    boolean symbolIndexEnabled;

    public List<ContextProvider> forCommand(GatherContext command) {
        List<ContextProvider> providers = new java.util.ArrayList<>();
        for (ContextCredential cred : unpack(command)) {
            // Old queued commands have no platform. Omit only that optional source; never guess
            // a forge or discard the other sources and credential-free repository rules.
            if ("code".equals(cred.type()) && !"github".equals(cred.platform()) && !"gitlab".equals(cred.platform())) {
                org.jboss.logging.Logger.getLogger(WorkerContextClients.class)
                        .warn("Skipping code context without a supported account platform; dispatch fresh credentials to restore it");
                continue;
            }
            switch (cred.type()) {
                case "jira" -> providers.add(new JiraContextProvider(jiraConfig(cred), mapper));
                case "confluence" -> providers.add(new ConfluenceContextProvider(confluenceConfig(cred), mapper));
                case "github-issues" ->
                        providers.add(new GitHubIssueContextProvider(gitHubIssueConfig(cred), mapper));
                case "gitlab-issues" ->
                        providers.add(new GitLabIssueContextProvider(gitLabIssueConfig(cred), mapper));
                case "code" -> providers.add(new CodeContextProvider(readerFor(cred), codeReferences.all(),
                        CodeContextConfig.parsePathAllowList(cred.projectKeys()),
                        symbolIndexEnabled ? symbolIndex : null));
                default -> throw new IllegalStateException("Unsupported context provider type: " + cred.type());
            }
        }
        // Added unconditionally, outside the credential loop: repository rules need no credential and
        // no registry entry, so a team gets them without an operator configuring anything — including
        // on a deployment where no external context source is registered at all.
        providers.add(new RulesContextProvider());
        // The same for the CI state and scanning alerts, read at diff-fetch (review quality increment 6a).
        providers.add(new CiContextProvider());
        return providers;
    }

    private List<ContextCredential> unpack(GatherContext command) {
        String cipher = command.contextCredential();
        if (cipher == null || cipher.isBlank()) {
            return List.of();
        }
        String workspace = ReviewIds.parse(command.reviewId()).repo().workspace();
        try {
            return mapper.readValue(encryption.decryptString(cipher, ContextCredential.aad(workspace)), CRED_LIST);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to unpack context credentials for " + workspace, e);
        }
    }

    private static JiraConfig jiraConfig(ContextCredential cred) {
        return new JiraConfig(cred.baseUrl(), cred.authKind(), cred.username(), cred.secret(),
                JiraTicketKeys.parseProjectKeys(cred.projectKeys()));
    }

    private static ConfluenceConfig confluenceConfig(ContextCredential cred) {
        // projectKeys carries the optional space-key allow-list for Confluence (same generic registry column).
        return new ConfluenceConfig(cred.baseUrl(), cred.authKind(), cred.username(), cred.secret(),
                ConfluenceLinks.parseSpaceKeys(cred.projectKeys()));
    }

    private GitHubIssueConfig gitHubIssueConfig(ContextCredential cred) {
        // projectKeys carries the optional owner/repo allow-list (same generic registry column).
        return new GitHubIssueConfig(cred.baseUrl(), cred.authKind(), cred.secret(),
                GitHubIssueRefs.parseRepoAllowList(cred.projectKeys())).withMeter(contextMeter(cred));
    }

    /**
     * A context key's requests are counted under its provider: the credential names no forge user. A credential from
     * an orchestrator older than the provider id is counted as unidentified.
     */
    private dev.codespire.http.usage.ForgeApiMeter contextMeter(ContextCredential cred) {
        return new dev.codespire.http.usage.ForgeApiMeter(forgeApiCounters,
                dev.codespire.http.usage.ForgeApiSources.context(cred.baseUrl(), cred.providerId()));
    }

    private static GitLabIssueConfig gitLabIssueConfig(ContextCredential cred) {
        // projectKeys carries the optional group/project allow-list (same generic registry column).
        return new GitLabIssueConfig(cred.baseUrl(), cred.authKind(), cred.secret(),
                GitLabIssueRefs.parseProjectAllowList(cred.projectKeys()));
    }

    /** Select the reader explicitly from the account platform carried on the wire. */
    private SourceFileReader readerFor(ContextCredential cred) {
        CodeContextConfig config = new CodeContextConfig(cred.baseUrl(), cred.authKind(), cred.secret(),
                CodeContextConfig.parsePathAllowList(cred.projectKeys())).withMeter(contextMeter(cred));
        SourceFileReader reader = switch (cred.platform() == null ? "" : cred.platform()) {
            case "gitlab" -> new GitLabSourceFileReader(config);
            case "github" -> new GitHubSourceFileReader(config);
            default -> throw new IllegalArgumentException("Code source has no supported account platform");
        };
        return new CircuitBreakingSourceFileReader(reader);
    }

}
