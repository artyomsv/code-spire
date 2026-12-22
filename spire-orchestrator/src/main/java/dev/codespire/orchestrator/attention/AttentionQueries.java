package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionOrder;
import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.caps.CapPolicy;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.caps.SpendWindow;
import dev.codespire.orchestrator.dlq.DlqRepository;
import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Every orchestrator-side condition, evaluated fresh on each call. Nothing is stored and
 * nothing is cached: the panel's whole correctness argument is that a row cannot outlive
 * the state that produced it.
 *
 * <p>Aggregate conditions (stuck reviews, failed reviews, dead-letter entries) emit ONE row
 * carrying a count rather than one row per record. A stalled broker produces dozens of stuck
 * reviews at once, and thirty rows saying the same thing is the failure this panel exists to
 * avoid.
 */
@ApplicationScoped
public class AttentionQueries {

    @Inject
    DataSource dataSource;

    @Inject
    DlqRepository dlq;

    @Inject
    LlmModelPricer pricer;

    @Inject
    CostAttentionAcks acks;

    @Inject
    SpendGate spendGate;

    @Inject
    CapPolicy capPolicy;

    @Inject
    SpendWindow spendWindow;

    @Inject
    RunAttentionRows runRows;

    /** Where a missing price is fixed for a catalog model, and whether the catalog URL is stale. */
    @Inject
    LlmCatalogAttention catalogAttention;

    @Inject
    ReviewDiffLimitAttention diffLimitAttention;

    /** The LLM provider and model rows: a missing default, an unpriced or mismatched model, a provider off. */
    @Inject
    LlmProviderAttentionRows llmRows;

    /** The stalled, failed and degraded reviews. */
    @Inject
    ReviewAttentionRows reviewRows;

    /** An account close to its forge's API rate limit, or refused for one. */
    @Inject
    ForgeApiLimitAttentionRows forgeApiLimitRows;

    /** In {@link AttentionOrder}: blockers, then review problems, then newest first, then code and subject. */
    public List<AttentionView> collect() {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            llmRows.defaultRows(c, rows);
            scmProviderRows(c, rows);
            accountScopeRows(c, rows);
            contextMigrationRows(c, rows);
            dev.codespire.orchestrator.repository.RepositoryAttentionRows.collect(c, rows);
            dev.codespire.orchestrator.work.WorkAttentionRows.collect(c, rows);
            buildDefaultsPricingRows(c, rows);
            llmRows.repositoryRows(c, rows);
            ProviderKeyAttentionRows.collect(c, rows);
            reviewRows.collect(c, rows);
            HarnessRefusalAttentionRows.collect(c, rows);
            LabelFailureAttentionRows.collect(c, rows);
            ChecksUnreadableAttentionRows.collect(c, rows);
            runRows.collect(c, rows);
            credentialRows(c, rows);
            costRows(c, rows);
            catalogAttention.staleRow(rows);
            diffLimitAttention.collect(rows);
            forgeApiLimitRows.collect(rows);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to evaluate attention conditions", e);
        }
        deadLetterRows(rows);
        capRows(rows);
        rows.sort(AttentionOrder.ORDER);
        return rows;
    }

    /**
     * A repository whose saved build setup names a model that cannot price what its harness reports.
     *
     * <p>The refusal itself happens at dispatch, which is correct — but by then a person has written a
     * ticket, applied a label and approved a plan, and the item stops with a rate nobody was asked for.
     * This row says it before any of that, and it is the repository's row rather than the deployment's,
     * because each repository chooses its own harness and model.
     *
     * <p>Priceability comes from the {@link LlmModelPricer} the dispatch consults (LlmProviderAttentionRows): a
     * second definition of "priced" could disagree with the gate that refuses the run.
     */
    private void buildDefaultsPricingRows(Connection c, List<AttentionView> rows) throws SQLException {
        record Setup(String repository, String harness, String model) {}
        List<Setup> setups = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT r.workspace || '/' || r.slug AS repository, d.harness, d.model
                  FROM repository_build_defaults d JOIN repository r ON r.id = d.repository_id
                 WHERE r.enabled = TRUE AND d.pay_with <> 'SUBSCRIPTION'
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) setups.add(new Setup(rs.getString("repository"), rs.getString("harness"), rs.getString("model")));
        }
        for (Setup setup : setups) {
            List<TokenType> unpriced = pricer.unpricedTypes(setup.model(), setup.harness());
            if (unpriced.isEmpty()) {
                continue;
            }
            rows.add(new AttentionView("BUILD_MODEL_NOT_PRICEABLE", Severity.WARNING, setup.repository(),
                    catalogAttention.catalogText(setup.model(), unpriced).orElse(
                    "This repository builds with " + setup.model() + " on " + setup.harness()
                            + ", which has no price for "
                            + unpriced.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(", "))
                            + ". A build is refused before it starts until each type has a rate, or is marked"
                            + " as one this vendor does not bill, in Settings → AI providers → Models."),
                    "/settings/ai-providers?tab=models"));
        }
    }

    private void accountScopeRows(Connection c, List<AttentionView> rows) throws SQLException {
        try (var ps = c.prepareStatement("SELECT id, name, type, role, reported_scopes, scopes_checked_at FROM scm_provider "
                + "WHERE enabled = TRUE AND reported_scopes IS NOT NULL"); var rs = ps.executeQuery()) {
            while (rs.next()) {
                if (dev.codespire.orchestrator.provider.ProviderClients.scopesNeedAttention(rs.getString("type"),
                        dev.codespire.orchestrator.provider.ProviderRole.valueOf(rs.getString("role")), rs.getString("reported_scopes"))) {
                    rows.add(new AttentionView("ACCOUNT_SCOPE_ADVICE", Severity.WARNING, rs.getString("name"),
                            "The token's reported scopes do not include the expected "
                                    + ("FACTORY".equals(rs.getString("role")) ? "write" : "read")
                                    + " scope. Check the account's permissions; reported scopes alone cannot establish access.",
                            editLink("/settings/accounts", rs.getObject("id", UUID.class)))
                            .withSince(StoredTime.of(rs, "scopes_checked_at")));
                }
            }
        }
    }

    private void contextMigrationRows(Connection c, List<AttentionView> rows) throws SQLException {
        // Disabled sources also need recovery before a later release removes the legacy columns.
        try (var ps = c.prepareStatement("SELECT id, name FROM context_provider WHERE account_id IS NULL");
             var rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new AttentionView("CONTEXT_ACCOUNT_MIGRATION_REQUIRED", Severity.WARNING, rs.getString("name"),
                        "This source still holds a legacy credential and cannot resolve. Select a compatible account to restore it.",
                        editLink("/settings/context", rs.getObject("id", UUID.class))));
            }
        }
    }

    private void scmProviderRows(Connection c, List<AttentionView> rows) throws SQLException {
        // role = 'REVIEWER' on both queries: since V44 a workspace may also hold a FACTORY row, which
        // reviews nothing. Counting it here said "source control is configured" for a deployment
        // that could review no pull request, and warned about a push identity that holds no
        // conversation.
        if (count(c, "SELECT COUNT(*) FROM scm_provider WHERE enabled = TRUE AND role = 'REVIEWER'") == 0) {
            rows.add(new AttentionView("SCM_PROVIDER_MISSING", Severity.BLOCKING, null,
                    "No enabled source-control provider is configured, so no pull request can be reviewed.",
                    "/settings/accounts"));
        }
        // bot_account_id is NOT NULL DEFAULT '' while bot_username is a nullable TEXT, so both
        // blank forms have to be tested. Either field alone is enough to identify the bot.
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, name FROM scm_provider
                 WHERE enabled = TRUE
                   AND role = 'REVIEWER'
                   AND (bot_account_id IS NULL OR bot_account_id = '')
                   AND (bot_username   IS NULL OR bot_username   = '')
                 ORDER BY name
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new AttentionView("BOT_IDENTITY_UNRESOLVED", Severity.WARNING, rs.getString("name"),
                        "The bot's own identity could not be resolved, so it cannot recognise its own "
                                + "comments and will not hold a conversation.",
                        editLink("/settings/accounts", rs.getObject("id", UUID.class))));
            }
        }
    }

    /**
     * A credential the provider refused, across all three registries. Only an explicit FALSE
     * qualifies: NULL means never checked, which is not a problem and would otherwise nag for
     * every provider whose Check button was never pressed. Disabled providers are excluded —
     * they cannot break a review.
     */
    private void credentialRows(Connection c, List<AttentionView> rows) throws SQLException {
        for (Registry registry : Registry.values()) {
            credentialRows(c, rows, registry);
        }
    }

    private void credentialRows(Connection c, List<AttentionView> rows, Registry registry)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(registry.rejectedCredentials);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String detail = rs.getString("last_check_error");
                rows.add(new AttentionView("CREDENTIAL_REJECTED", Severity.WARNING, rs.getString("name"),
                        "The " + registry.credential + " was rejected"
                                + (detail == null || detail.isBlank() ? "." : ": " + detail),
                        registry.link(rs.getObject("id", UUID.class)))
                        .withSince(StoredTime.of(rs, "last_check_at")));
            }
        }
    }

    /**
     * The three registries that hold a credential, each carrying the whole query that reads it.
     *
     * <p>One query per registry rather than one query with the table name concatenated in. A table
     * name cannot be a bind parameter — {@link PreparedStatement} binds values, not identifiers — so
     * the previous form had no way to state its safety except a comment asserting the argument was
     * always a constant. That is true and unverifiable, and it is the shape a scanner cannot tell
     * apart from the injectable version. Written out, there is no runtime string building left to
     * reason about, and the cost is three lines of near-identical SQL.
     */
    private enum Registry {

        SCM("""
                SELECT id, name, last_check_error, last_check_at FROM scm_provider
                 WHERE enabled = TRUE AND last_check_ok = FALSE
                 ORDER BY name""",
                "/settings/accounts", "source-control provider's credential"),

        // One row for each key, named after it; the message names its provider. A check and a run both mark a refusal.
        LLM("""
                SELECT p.id, k.label AS name, 'check or replace it under provider ' || p.name AS last_check_error,
                       k.rejected_at AS last_check_at
                  FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id
                 WHERE k.auth_mode = 'API_KEY' AND k.erased_at IS NULL AND k.enabled AND p.enabled
                   AND k.rejected_at IS NOT NULL
                 ORDER BY k.label""",
                "/settings/ai-providers", "API key"),

        CONTEXT("""
                SELECT id, name, last_check_error, last_check_at FROM context_provider
                 WHERE enabled = TRUE AND last_check_ok = FALSE
                 ORDER BY name""",
                "/settings/context", "context provider's credential");

        private final String rejectedCredentials;
        private final String settingsPath;
        private final String credential;

        Registry(String rejectedCredentials, String settingsPath, String credential) {
            this.rejectedCredentials = rejectedCredentials;
            this.settingsPath = settingsPath;
            this.credential = credential;
        }

        /** An API key is replaced in its row, not in its provider's form, so that link opens the page alone. */
        private String link(UUID id) {
            return this == LLM ? settingsPath : editLink(settingsPath, id);
        }
    }

    /**
     * A call the ledger could not price (rate missing at charge time) and a call whose reported
     * token breakdown did not sum to its own total (recorded as {@code TOTAL} instead of a split)
     * are both silent by construction: neither contributes to a money total, so a genuine $0.00
     * and "we could not account for N calls" would otherwise look identical on screen.
     *
     * <p>Both are counted only from each condition's acknowledgement watermark, and both are therefore
     * dismissable — the only rows here that are. {@link CostAttentionRow} carries the reasoning for
     * why, along with each row's own query and wording.
     */
    private void costRows(Connection c, List<AttentionView> rows) throws SQLException {
        for (CostAttentionRow row : CostAttentionRow.values()) {
            Backlog backlog = backlogSince(c, row.countQuery(), acks.since(row));
            if (backlog.calls() > 0) {
                rows.add(row.view(backlog.calls(), backlog.newest()));
            }
        }
    }

    /** Acknowledge a ledger-wide cost condition: calls already priced stop being counted. */
    void acknowledge(CostAttentionRow row) {
        acks.acknowledge(row);
    }

    /**
     * Whether deployment-wide usage over the configured window exceeds either cap right now, asking
     * the exact question {@link SpendGate#decide()} asks before every paid call. Sharing the decision,
     * rather than re-comparing usage against the caps here, is what keeps this row and the two
     * enforcement sites (the pre-spend gate, the conversation gate) from drifting on what "over the
     * cap" means — a drift in a money gate is invisible until it fails to fire.
     *
     * <p>Carries no acknowledgement, unlike {@link CostAttentionRow}: those describe calls already made
     * that no fix can un-make, while this describes usage right now, so it clears on its own once the
     * charges that tripped it age out of the window or the operator raises the limit — never stored,
     * never dismissed, exactly this panel's contract.
     */
    // Package-private so the degraded-ledger row can be driven without a DataSource: collect() opens a
    // connection before it ever reaches here, which would make the test assert on the wrong failure.
    void capRows(List<AttentionView> rows) {
        SpendGate.Decision decision = spendGate.decide();
        if (decision.ledgerUnreadable()) {
            rows.add(new AttentionView("CAP_UNENFORCEABLE", Severity.WARNING, null,
                    "A spend cap is configured but its usage ledger could not be read, so no paid call "
                            + "is being refused right now. See the orchestrator log for the database "
                            + "error.", "/settings/general"));
            return;
        }
        if (decision.allowed()) {
            return;
        }
        rows.add(new AttentionView("CAP_REACHED", Severity.BLOCKING, null,
                capitalize(decision.refusal().detail()) + "." + recoveryClause(), "/settings/general"));
    }

    /**
     * The earliest instant any capacity can return — the oldest in-window charge ageing out — stated as
     * the lower bound it is.
     *
     * <p>NOT the instant the cap clears, which is what an earlier wording ("Capacity returns at …")
     * claimed. Ageing one charge out restores capacity only when usage exceeds the cap by no more than
     * that charge's own contribution: with a call cap of 100 and 300 calls in the window, the named
     * instant takes usage to 299 and changes nothing. Computing the true instant means walking charges
     * oldest-first until the remainder falls under the cap; the honest lower bound costs nothing and this
     * project's own ADR argues that a number documented as exact and then observed to be wrong destroys
     * trust in it.
     *
     * <p>Empty when the ledger read failed, which leaves the row's own detail as the only wording rather
     * than a fabricated instant.
     */
    private String recoveryClause() {
        return spendWindow.oldestChargeAt(Instant.now().minus(capPolicy.window()))
                .map(oldest -> " No capacity returns before "
                        + oldest.plus(capPolicy.window()).truncatedTo(ChronoUnit.SECONDS) + ".")
                .orElse("");
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private void deadLetterRows(List<AttentionView> rows) {
        int pending = dlq.countPending();
        if (pending > 0) {
            rows.add(new AttentionView("DLQ_PENDING", Severity.WARNING, null,
                    pending + " message(s) failed processing and are waiting in the dead-letter queue.",
                    "/settings/dlq").withSince(dlq.newestPendingAt()));
        }
    }

    /**
     * Deep-links to the one provider that needs changing, rather than to a page the operator then
     * has to search. A row that names a specific record should land the reader on that record: with
     * several providers registered, "go to Settings" leaves them working out which row was meant.
     * Aggregate rows (stuck reviews, dead-letter entries) keep a plain page link — they name no
     * single record to open.
     */
    private static String editLink(String page, UUID id) {
        return page + "?edit=" + id;
    }

    private static int count(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Unacknowledged calls and when the newest of them was priced (null when there are none). */
    private record Backlog(int calls, Instant newest) {
    }

    /** As {@link #count}, for a query bounded by one acknowledgement watermark that also reads its newest time. */
    private static Backlog backlogSince(Connection c, String sql, Instant watermark) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(watermark));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Backlog(0, null);
                }
                Timestamp newest = rs.getTimestamp(2);
                return new Backlog(rs.getInt(1), newest == null ? null : newest.toInstant());
            }
        }
    }
}
