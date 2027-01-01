package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.llm.LlmModelRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.sql.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * What a repository builds with, so a person does not type it per work item (M3.5 part B).
 *
 * <p>Every value is checked against what this deployment can actually run: a harness without an agent
 * image and a model the catalog does not offer are both refused at dispatch today — after the operator
 * has typed them, approved a plan and waited. Refusing at save time moves that answer to where it can
 * be acted on, and the dispatch check stays, because a catalog can change in between.
 */
@ApplicationScoped
public class BuildDefaults {
    @Inject DataSource dataSource;
    @Inject FactoryConfig config;
    @Inject LlmModelRegistry models;
    @Inject dev.codespire.orchestrator.llm.LlmModelPricer pricer;
    @Inject HarnessCatalogues catalogues;
    @Inject HarnessCredentialPool pool;
    @Inject CheckTools tools;

    /** The verify time limit a setup gets when none is typed; capped by the deployment's wall clock. */
    public static final long DEFAULT_VERIFY_SECONDS = 1800, MIN_VERIFY_SECONDS = 60;
    /** How a repository prepares its work (M4 slice 3): the ticket copied as one step, or a written spec and plan. */
    public static final String COMPOSED = "composed", GENERATED = "generated";
    private static final List<String> PREPARATIONS = List.of(COMPOSED, GENERATED);

    /**
     * @param revision 0 when the repository has none yet, with null coordinates — "not set" is a state
     *     the setup screen has to render, and a zero-revision row is the same answer a save rejects
     * @param effort the thinking level, or null for the model's own default — a real choice, not a gap
     * @param payWith {@code API_KEY} or {@code SUBSCRIPTION} (M3.5 part F)
     * @param verifyCommands the checks verify runs, in order (M4); empty means no build is verified
     * @param verifyTimeoutSeconds the limit for all of them together
     * @param preparation {@link #COMPOSED} or {@link #GENERATED} (M4 slice 3); composed when no row exists
     * @param toolchain the toolchain image builds and their checks run in ({@link ToolchainImages}), or null for the
     *     harness's own image
     * @param verifyTools the tools of each check, one list for each command in the same order; an empty one is the agent image
     */
    public record Defaults(long revision, String baseBranch, String harness, String model, String effort,
                           String payWith, List<String> verifyCommands, long verifyTimeoutSeconds,
                           String updatedBy, Instant updatedAt, String preparation, String toolchain, List<List<String>> verifyTools) {
        public Defaults {
            verifyTools = verifyTools == null || verifyTools.isEmpty() ? CheckTools.noTools(verifyCommands) : List.copyOf(verifyTools);
        }
        public static Defaults none() { return new Defaults(0, null, null, null, null, null, List.of(), DEFAULT_VERIFY_SECONDS, null, null, COMPOSED, null, null); }
        public boolean set() { return revision > 0; }
        /** The image a build of this setup runs in. */
        public HarnessImage image() { return new HarnessImage(harness, toolchain); }
    }

    /**
     * @param effort null for the model's own default
     * @param payWith null or blank for an API key, which is what every setup paid with before part F
     * @param preparation null keeps the stored value: a form that does not offer the choice must not reset it
     * @param toolchain a name listed for the harness, or blank for the harness's own image. Null is a caller that does not
     *     know the choice: it keeps the stored name while the harness stays the same, because names belong to one harness
     * @param verifyTools one list for each command. Null, from a caller that does not know them, keeps the stored ones ({@link CheckTools#toStore})
     */
    public record Input(long expectedRevision, String baseBranch, String harness, String model, String effort,
                        String payWith, List<String> verifyCommands, Long verifyTimeoutSeconds, String preparation, String toolchain, List<List<String>> verifyTools) {
        /** Every caller written before the tools of a check keeps what is stored. */
        public Input(long expectedRevision, String baseBranch, String harness, String model, String effort, String payWith,
                     List<String> verifyCommands, Long verifyTimeoutSeconds, String preparation, String toolchain) {
            this(expectedRevision, baseBranch, harness, model, effort, payWith, verifyCommands, verifyTimeoutSeconds, preparation, toolchain, null);
        }

        /** Every caller written before the toolchain images keeps what is stored. */
        public Input(long expectedRevision, String baseBranch, String harness, String model, String effort, String payWith,
                     List<String> verifyCommands, Long verifyTimeoutSeconds, String preparation) {
            this(expectedRevision, baseBranch, harness, model, effort, payWith, verifyCommands, verifyTimeoutSeconds, preparation, null);
        }

        /** Every caller written before the preparation setting keeps what is stored. */
        public Input(long expectedRevision, String baseBranch, String harness, String model, String effort, String payWith,
                     List<String> verifyCommands, Long verifyTimeoutSeconds) {
            this(expectedRevision, baseBranch, harness, model, effort, payWith, verifyCommands, verifyTimeoutSeconds, null);
        }

        /** Every caller written before M4 declares no checks and takes the default limit. */
        public Input(long expectedRevision, String baseBranch, String harness, String model, String effort, String payWith) {
            this(expectedRevision, baseBranch, harness, model, effort, payWith, List.of(), null);
        }

        /** Every caller written before thinking levels existed keeps the model's own default. */
        public Input(long expectedRevision, String baseBranch, String harness, String model) {
            this(expectedRevision, baseBranch, harness, model, null, null);
        }

        /** Every caller written before payment modes existed pays with an API key. */
        public Input(long expectedRevision, String baseBranch, String harness, String model, String effort) {
            this(expectedRevision, baseBranch, harness, model, effort, null);
        }
    }

    /** A refusal that names its rule, so the screen can say what to change rather than "400". */
    private boolean knownAndEnabled(String model) {
        try {
            return models.isKnownAndEnabled(model);
        } catch (LlmModelRegistry.CatalogueUnavailable unreadable) {
            throw new Refused("catalogue_unavailable");
        }
    }

    public static final class Refused extends RuntimeException {
        private final String reason;
        Refused(String reason) { super(reason); this.reason = reason; }
        public String reason() { return reason; }
    }

    public Defaults get(UUID repository) {
        try (Connection c = dataSource.getConnection()) { return get(c, repository, false); }
        catch (SQLException failure) { throw database(failure); }
    }

    /**
     * On the caller's connection, so the automatic preparation can compare the setup it composed from
     * against the saved one INSIDE the transaction that registers the result (M3.5 part C).
     */
    public Defaults get(Connection c, UUID repository, boolean lock) throws SQLException {
        String sql = "SELECT revision,base_branch,harness,model,effort,pay_with,updated_by,updated_at,verify_commands,verify_timeout_seconds,preparation,toolchain,verify_tools"
                + " FROM repository_build_defaults WHERE repository_id=?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : Defaults.none();
            }
        }
    }

    /** The setup in the current row, by column name; none when an outer join found no row. */
    static Defaults read(ResultSet rs) throws SQLException {
        if (rs.getString("base_branch") == null) return Defaults.none();
        return new Defaults(rs.getLong("revision"), rs.getString("base_branch"), rs.getString("harness"), rs.getString("model"),
                rs.getString("effort"), rs.getString("pay_with"), List.of((String[]) rs.getArray("verify_commands").getArray()),
                rs.getLong("verify_timeout_seconds"), rs.getString("updated_by"), rs.getTimestamp("updated_at").toInstant(),
                rs.getString("preparation"), rs.getString("toolchain"), CheckTools.ofColumn(rs.getString("verify_tools")));
    }

    /**
     * Transactional for the same reason {@code WorkPolicyRegistry.save} is: without one, every
     * statement commits on its own and the two {@code FOR UPDATE} locks below are released the moment
     * they are taken. Two operators could then both read revision N and both write, and the second
     * would silently overwrite the first — the exact loss the expected revision exists to prevent.
     */
    @Transactional
    public Defaults save(UUID repository, Input input, String actor) {
        if (input == null) throw new Refused("build_defaults_required");
        if (actor == null || actor.isBlank()) throw new Refused("operator_identity_required");
        String branch = strip(input.baseBranch()), harness = strip(input.harness()), model = strip(input.model());
        String effort = strip(input.effort());
        if (branch == null) throw new Refused("base_branch_blank");
        // The branch, the harness and the model are checked against the rules the DISPATCH applies, not
        // against a second opinion written here. A value that passes here and fails there would put the
        // refusal back where this slice is taking it away from: after an approval, mid-item.
        if (!DispatchRequestParser.isRefName(branch)) throw new Refused("base_branch_invalid");
        // An exact key, no case folding, as at DispatchRequestParser.java:73.
        if (harness == null || !config.configuredAgentImages().containsKey(harness))
            throw new Refused("harness_unconfigured");
        if (model == null || !DispatchRequestParser.isModelName(model)) throw new Refused("model_name_invalid");
        String payWith = HarnessRefusals.buildSetupPayWith(harness, input.payWith());
        // Read before the lock, because the checks below need what a save that names no image or preparation keeps.
        Defaults before = get(repository);
        HarnessImage image = imageToStore(harness, input.toolchain(), before);
        checkAgainstTheHarness(image, model, effort);
        if (payWith.equals(dev.codespire.contract.work.PayWith.SUBSCRIPTION)) {
            // A subscription is not priced per token, so the model needs no rates and no catalogue entry
            // — the harness's own list above is what says it can run. What it does need is a seat.
            if (!pool.hasSubscription(harness)) throw new Refused("subscription_not_signed_in");
        } else {
            // Exactly what the dispatch refuses, asked here: the model must be offered, and it must price
            // every token type this harness can report. A model disabled AFTER this save is refused at
            // dispatch too (WorkRunAssembly), so the two no longer disagree in either direction.
            // Asked of the resolver, as the harness offer is, so an alias or a manual model shadowing a catalog
            // entry saves exactly when it is offered. A model table that cannot be read refuses, never passes.
            if (!knownAndEnabled(model)) throw new Refused("model_unknown");
            var unpriced = pricer.unpricedTypes(model, harness);
            if (!unpriced.isEmpty()) throw new Refused("model_pricing_incomplete:"
                    + unpriced.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(",")));
        }
        CheckTools.Checks checks = tools.toStore(input, before);
        String preparation = preparation(input.preparation());
        // A specification and a plan run in the harness's own image, whatever image the builds run in.
        if (image.toolchain() != null && GENERATED.equals(preparation == null ? before.preparation() : preparation))
            checkAgainstTheHarness(new HarnessImage(harness, null), model, effort);
        long timeout = verifyTimeout(input.verifyTimeoutSeconds());
        try (Connection c = dataSource.getConnection()) {
            // Same lock order as the policy save: the repository row first, so a save cannot interleave
            // with a repository or account edit that decides whether these coordinates can run at all.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM repository WHERE id=? FOR UPDATE")) {
                ps.setObject(1, repository);
                try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new Refused("repository_unknown"); }
            }
            Defaults stored = get(c, repository, true);
            // What is kept was read and checked before the lock. A save that landed in between may have changed it.
            if (stored.revision() != input.expectedRevision() || stored.revision() != before.revision())
                throw new Refused("build_defaults_changed");
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO repository_build_defaults(repository_id,base_branch,harness,model,effort,updated_by,pay_with,
                        verify_commands,verify_timeout_seconds,toolchain,verify_tools,preparation)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb,COALESCE(?::text,'composed'))
                    ON CONFLICT (repository_id) DO UPDATE SET base_branch=excluded.base_branch,harness=excluded.harness,
                        model=excluded.model,effort=excluded.effort,updated_by=excluded.updated_by,updated_at=now(),
                        pay_with=excluded.pay_with,verify_commands=excluded.verify_commands,
                        verify_timeout_seconds=excluded.verify_timeout_seconds,toolchain=excluded.toolchain,verify_tools=excluded.verify_tools,
                        preparation=CASE WHEN ?::text IS NULL THEN repository_build_defaults.preparation ELSE excluded.preparation END,
                        revision=repository_build_defaults.revision+1
                    """)) {
                ps.setObject(1, repository); ps.setString(2, branch); ps.setString(3, harness);
                ps.setString(4, model); ps.setString(5, effort); ps.setString(6, actor); ps.setString(7, payWith);
                ps.setArray(8, c.createArrayOf("text", checks.commands().toArray())); ps.setLong(9, timeout);
                ps.setString(10, image.toolchain()); ps.setString(11, CheckTools.column(checks.tools()));
                // Twice: null keeps what is stored, and a first save with none takes the column default.
                ps.setString(12, preparation); ps.setString(13, preparation);
                ps.executeUpdate();
            }
            // Saving a setup is the repair for "this repository has no build setup", so the items that
            // were refused for it are made due again rather than waiting out a backoff they have
            // outlived. Same transaction: a save that rolls back must not leave items woken for nothing.
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE work_item_preparation_attempt SET retry_after=now()
                     WHERE work_item_id IN (SELECT id FROM work_item WHERE repository_id=?)
                    """)) {
                ps.setObject(1, repository); ps.executeUpdate();
            }
            return get(c, repository, false);
        } catch (SQLException failure) { throw database(failure); }
    }

    /**
     * Whether the chosen harness can run this model, at this thinking level (M3.5 part M).
     *
     * <p><b>Only when the harness's own list is known.</b> When it is not — no answer from the run worker
     * yet, an image built without its catalogue, one that could not be read or reached — this does NOT
     * refuse, and that is a decision rather than an oversight. The check exists to stop an avoidable
     * wrong choice; when nothing can know which choice is wrong, refusing every save would lock the
     * operator out of the build setup altogether over a background answer that has not arrived, and a
     * development stack with no run worker would never be able to save one at all. The failure it lets
     * through is the one that existed before this check — a model the harness cannot run is refused when
     * the run starts — and the screen says the list could not be read, so the gap is visible.
     *
     * <p>A thinking level, though, IS refused when the list is unknown. There is nothing to check it
     * against, and a level the model does not offer would be passed to the vendor as it stands.
     *
     * <p>A toolchain image is asked about itself, not about the harness's own image, and one that this deployment does
     * not list is refused by name.
     */
    private void checkAgainstTheHarness(HarnessImage image, String model, String effort) {
        catalogues.refusal(image, model, effort).ifPresent(reason -> { throw new Refused(reason); });
    }

    /**
     * The image a save stores: the one it names, or the stored one when it names none. A caller that does not know the
     * choice must not drop it unseen, or the next build runs without its toolchain.
     */
    private static HarnessImage imageToStore(String harness, String typed, Defaults stored) {
        if (typed != null) return new HarnessImage(harness, typed);
        return new HarnessImage(harness, harness.equals(stored.harness()) ? stored.toolchain() : null);
    }

    /** What a preparation of this setup binds for its checks ({@link CheckTools#images}). */
    public List<dev.codespire.contract.work.CheckImage> checkImages(Defaults setup) { return tools.images(setup); }

    /**
     * The preparation a save stores (M4 slice 3), or null to keep the stored one: a form that does not show
     * the choice sends none, and must not switch a repository back. Refused by name before the table's CHECK
     * would turn an unknown value into a 500.
     */
    private String preparation(String typed) {
        String preparation = strip(typed);
        if (preparation == null) return null;
        if (!PREPARATIONS.contains(preparation)) throw new Refused("preparation_invalid");
        return preparation;
    }

    /** At most the deployment's wall clock: a verify holds one of the run worker's build slots and its ack window. */
    private long verifyTimeout(Long typed) {
        long timeout = typed == null ? Math.min(DEFAULT_VERIFY_SECONDS, config.wallClockSeconds()) : typed;
        if (timeout < MIN_VERIFY_SECONDS || timeout > config.wallClockSeconds()) throw new Refused("verify_timeout_out_of_range");
        return timeout;
    }

    private static IllegalStateException database(SQLException failure) {
        return new IllegalStateException("The repository build defaults could not be read or saved", failure);
    }

    /** strip(), not trim(): the dispatch parser strips, and two whitespace rules is one rule too many. */
    private static String strip(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
