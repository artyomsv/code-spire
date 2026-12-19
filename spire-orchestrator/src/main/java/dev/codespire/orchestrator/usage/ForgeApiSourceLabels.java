package dev.codespire.orchestrator.usage;

import dev.codespire.http.usage.ForgeApiSources;
import dev.codespire.orchestrator.context.ContextProviderRegistry;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;

/**
 * Says whose a usage source is. A source is an API host with the forge's own user id, or a context provider's id;
 * the names an operator knows are read from the two registries at the time of the question, so a renamed account
 * shows its new name and a removed one says so.
 */
@ApplicationScoped
public class ForgeApiSourceLabels {

    static final String UNIDENTIFIED = "Unidentified";
    static final String KIND_SCM = "scm";
    static final String KIND_CONTEXT = "context";
    static final String KIND_UNIDENTIFIED = "unidentified";
    private static final int SOURCE_PARTS = 3;

    @Inject
    ProviderRegistry accounts;

    @Inject
    ContextProviderRegistry contextProviders;

    /** An SCM account as far as a source needs it. */
    public record KnownAccount(String id, String name, String host, String botAccountId) {
    }

    public record KnownContextProvider(String id, String name) {
    }

    /** Whose a source is: its label, its kind, and the SCM accounts it maps to (empty for the other kinds). */
    public record Owner(String label, String kind, List<String> accountIds) {
    }

    /** The accounts and context providers known at one moment. Pure, so the mapping is tested without a database. */
    public record Directory(List<KnownAccount> accounts, List<KnownContextProvider> contextProviders) {

        public Owner ownerOf(String source) {
            String[] parts = source == null ? new String[0] : source.split("\\|", SOURCE_PARTS);
            if (parts.length < SOURCE_PARTS || ForgeApiSources.isUnidentified(source)) {
                return new Owner(UNIDENTIFIED, KIND_UNIDENTIFIED, List.of());
            }
            String host = parts[1];
            String id = parts[2];
            return KIND_CONTEXT.equals(parts[0]) ? contextOwner(id) : scmOwner(host, id);
        }

        private Owner scmOwner(String host, String botAccountId) {
            List<KnownAccount> matching = accounts.stream()
                    .filter(account -> account.host().equals(host) && account.botAccountId().equals(botAccountId))
                    .toList();
            if (matching.isEmpty()) {
                return new Owner(removed(botAccountId), KIND_SCM, List.of());
            }
            String names = String.join(", ", matching.stream().map(KnownAccount::name).distinct().sorted().toList());
            return new Owner(names, KIND_SCM, matching.stream().map(KnownAccount::id).sorted().toList());
        }

        private Owner contextOwner(String providerId) {
            return contextProviders.stream().filter(provider -> provider.id().equals(providerId)).findFirst()
                    .map(provider -> new Owner(provider.name(), KIND_CONTEXT, List.of()))
                    .orElseGet(() -> new Owner(removed(providerId), KIND_CONTEXT, List.of()));
        }

        private static String removed(String id) {
            return "Removed account (" + id + ")";
        }
    }

    /**
     * What an account is called on the usage screens: the bot's own handle, because a source is one forge user and
     * two accounts may carry the same name (seen live: two accounts both named after their forge). The account's
     * name is the fallback for an account whose handle is not known yet.
     */
    static String shownName(String accountName, String botUsername) {
        return botUsername == null || botUsername.isBlank() ? accountName : botUsername.strip();
    }

    public Directory directory() {
        // Every account, whatever its forge: a source names an API host, and only that forge's accounts are on it.
        List<KnownAccount> known = accounts.list().stream()
                .map(account -> new KnownAccount(account.id(), shownName(account.name(), account.botUsername()),
                        ForgeApiSources.host(account.baseUrl()),
                        account.botAccountId() == null ? "" : account.botAccountId().strip()))
                .toList();
        List<KnownContextProvider> providers = contextProviders.list().stream()
                .map(provider -> new KnownContextProvider(provider.id(), provider.name())).toList();
        return new Directory(known, providers);
    }
}
