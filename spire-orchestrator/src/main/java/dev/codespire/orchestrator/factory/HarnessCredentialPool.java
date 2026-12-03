package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The keys a factory run may call the model with, and the order they are handed out in (FR-F12).
 *
 * <p><b>Separate from the reviewer's key, not shared carefully.</b> A run's credential goes to an
 * agent running an untrusted model on an untrusted work item at full shell access, which can read
 * its own environment. The reviewer's key never leaves this process. Taking the deployment's default
 * LLM provider for a run — which is what happened before this class — meant one exfiltration
 * disabled reviews and runs together, and a spend spike from a leaked key looked exactly like
 * legitimate factory use in the ledger. {@code scm_provider.role} settled the same argument for the
 * push identity; this is the model side of it.
 *
 * <p><b>A pool, because the factory's failure mode is exhaustion.</b> A reviewer makes one call and
 * reports a failure to a person. An agent works for an hour and can exhaust a key's quota mid-run,
 * and the runs behind it must not simply queue up behind a dead credential.
 *
 * <p><b>Two exhaustion states, because they need opposite treatment.</b> A rate limit is a promise —
 * capacity returns at a stated time and the pool heals itself. A rejection is an answer — the key is
 * wrong, revoked, or out of credit, and retrying it spends one request per run to learn nothing. A
 * single "unavailable until" column forces one of those to be wrong, and the direction that reads a
 * rejection as a pause is how a pool stops rotating while still looking healthy.
 *
 * <p><b>The rejection has one automatic producer; the rate limit has none.</b> A unit whose credential
 * sits in a model proxy (harness review runs by default, harness reviews step 3) reports
 * {@code CREDENTIAL_REJECTED} when the vendor answered 401 on a model call, and
 * {@link RunCredentialFeedback} marks the member. Every other unit, and every rate limit, is still
 * operator-driven: see {@code techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md}.
 * The rotation, the separation from the reviewer's key and the exhaustion refusal are all live; the
 * self-healing is live for a proxied unit's refused key only.
 */
@ApplicationScoped
public class HarnessCredentialPool {

    private static final Logger LOG = Logger.getLogger(HarnessCredentialPool.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final TypeReference<Map<String, Double>> NUMBERS = new TypeReference<>() { };

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /**
     * How long a member rests when the provider rate-limited it without saying for how long.
     *
     * <p>Bounded rather than indefinite: an unstated limit is still a promise that capacity returns,
     * and leaving the member out for ever would turn the recoverable state into the permanent one —
     * which is exactly the collapse the two states exist to prevent. An operator can shorten it by
     * clearing the member by hand.
     */
    @ConfigProperty(name = "spire.run.credential-rate-limit-default-seconds", defaultValue = "900")
    long defaultRateLimitSeconds;

    /**
     * One member with its key decrypted.
     *
     * <p>{@code toString} masks the key. A record prints every component, and
     * {@code LOG.debugf("selected %s", member)} is the obvious line for somebody to write — the same
     * reason {@code ExecuteRun} and {@code Credentials.Scm} mask theirs. A convention the type does
     * not enforce is one the type does not have.
     *
     * <p>{@code type} is the key's vendor ({@code openai}, {@code anthropic}, ...), and dispatch reads
     * it: a harness is paid only with a key of its own vendor ({@code HarnessPolicy.keyKind}), because a
     * key of another vendor is refused by the harness's endpoint and would be marked dead for it.
     *
     * <p>{@code label} and {@code baseUrl} are operator METADATA: they name the key in a vendor console
     * and in this pool's own listing, and {@code baseUrl} is validated on the way in like every sibling
     * registry's. The endpoint the agent calls is the harness image's, not this row's, so registering a
     * member against a self-hosted base URL does not change where the model call goes. Recorded in the
     * javadoc because the REST surface demands the field, which reasonably implies it routes something.
     */
    public record PoolMember(UUID id, String label, String type, String baseUrl, String apiKey) {

        @Override
        public String toString() {
            return "PoolMember[id=" + id + ", label=" + label + ", type=" + type
                    + ", baseUrl=" + baseUrl + ", apiKey=***]";
        }
    }

    /**
     * What the pool can offer, and when it cannot, WHY — because the three reasons need three
     * different people to do three different things.
     */
    public sealed interface Selection {

        /** A usable member. */
        record Chosen(PoolMember member) implements Selection {

            @Override
            public String toString() {
                return "Chosen[" + member + "]";
            }
        }

        /**
         * Nothing is available now, but a rate limit lifts at {@code capacityReturnsAt}.
         *
         * @param rejected how many members will NOT come back when it does. Carried because the wait
         *                 is only half the story: a pool of three with two refused and one resting
         *                 recovers to a single key, and an operator told only "retry then" waits for
         *                 members that are permanently dead. The attention row said this and the
         *                 dispatch refusal did not, which is the drift {@link PoolHealth} now closes.
         */
        record Resting(Instant capacityReturnsAt, int rejected) implements Selection {
        }

        /**
         * Every member was refused by its provider. Nothing returns without an operator: rotating
         * onto a rejected key spends a request per run to rediscover that it is dead.
         */
        record AllRejected(int count) implements Selection {
        }

        /** The pool has no enabled member at all — nothing is configured, or all are disabled. */
        record Empty() implements Selection {
        }
    }

    /**
     * Hand out the member that has rested longest, and record that it was used.
     *
     * <p>"Rested longest" rather than "least recently used" is the rotation this needs: a member that
     * was rate-limited an hour ago is a better bet than one that was rate-limited a minute ago, and a
     * member that has never been exhausted is the best bet of all. {@code last_used_at} then breaks
     * the tie, which is the ONLY ordering that applies to a healthy pool where nothing has ever been
     * exhausted — that is, to a working deployment most of the time.
     *
     * <p>Selection and the use stamp are ONE statement, so no caller can read a member and stamp it
     * in two steps and let a third dispatch interleave between them. It is deliberately NOT a lock:
     * two dispatches a millisecond apart may legitimately receive the same member, because a key is
     * not exclusive and serving two runs at once is what a pool is for. A probe confirms the spread
     * — eight concurrent sessions taking 320 members from a pool of four came out 80/80/80/80.
     *
     * <p>The statement is a WRITE, so callers must run every refusal they can before reaching it:
     * a request refused afterwards has consumed a rotation slot for a member it never used.
     *
     * <p><b>The ORDER BY and V52's partial index are one decision written twice, and only the index
     * is load-bearing.</b> Deleting {@code last_used_at NULLS FIRST} from this clause changes no
     * observable behaviour and no test can catch it, because the index carries that column as its
     * second key and Postgres returns rows in full index order anyway. Two reviews independently
     * failed to kill that mutation, which is worth recording so nobody hunts it a third time. What
     * IS asserted is the mechanism the rotation actually rests on — the use stamp above — and
     * removing that does fail a test. Change the index and this clause together.
     *
     * @param keyKind the key vendor the run's harness is paid with ({@code harness_credential.type}).
     *                Empty selects from every API key, as before key kinds were read.
     */
    public Selection select(Optional<String> keyKind) {
        String sql = """
                UPDATE harness_credential
                   SET last_used_at = now(), updated_at = now()
                 WHERE id = (
                       SELECT id FROM harness_credential
                        -- API keys only, and this is a CONTAINMENT boundary rather than a filter. A
                        -- subscription row holds the whole sign-in file, refresh token included; it is
                        -- reached only through selectSubscription, whose caller hands the agent a copy
                        -- with the refresh token removed. The rule lives here rather than in
                        -- a caller's discipline because three dispatch paths call this and each would
                        -- have to remember.
                        WHERE enabled AND auth_mode = 'API_KEY'
                          AND rejected_at IS NULL
                          AND (rate_limited_until IS NULL OR rate_limited_until <= now())
                          AND (CAST(? AS VARCHAR) IS NULL OR type = CAST(? AS VARCHAR))
                        ORDER BY exhausted_at NULLS FIRST, last_used_at NULLS FIRST
                        LIMIT 1)
                   -- Checked again here, after any wait for the row: a member switched off or erased
                   -- while this pick waited must not be returned, or its missing key would be read as
                   -- a corrupt one and the member marked refused (review of PR #179).
                   AND enabled AND erased_at IS NULL
                RETURNING id, label, type, base_url, api_key
                """;
        UUID chosen = null;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = HarnessKeys.queryOfKind(ps, keyKind)) {
            if (rs.next()) {
                chosen = rs.getObject("id", UUID.class);
                return new Selection.Chosen(decrypt(chosen, rs));
            }
        } catch (SQLException e) {
            // Not an empty pool: a read fault is not "you have no credentials", and answering Empty
            // would send an operator to configure keys they already have.
            throw new IllegalStateException("The harness credential pool could not be read", e);
        } catch (RuntimeException e) {
            // A key that cannot be DECRYPTED -- a rotated keyset, a row restored from a backup taken
            // under a different one, a broken AAD binding. EncryptionService throws
            // IllegalStateException, not SQLException, so this used to escape as a bare 500 with the
            // use stamp already committed: the member stayed in rotation and failed one dispatch in N
            // for ever, with nothing naming which member or why.
            //
            // Retired rather than merely reported, because the answer is the same as a provider
            // refusal: nothing but an operator brings it back.
            LOG.errorf(e, "harness credential %s could not be decrypted; it leaves the pool until an"
                    + " operator replaces it", chosen);
            markRejected(chosen);
            return whyNothingIsAvailable(keyKind);
        }
        return whyNothingIsAvailable(keyKind);
    }

    /**
     * Picks a signed-in seat of this harness and hands out its sign-in file (M3.5 part F).
     *
     * <p>Shared like an API key: several builds may use one seat at once, and the vendor's own limits
     * decide how much they get. An exclusive per-run lease was built and reviewed, and every round found
     * another race between workers; the reason for it — two agents refreshing one sign-in and logging each
     * other out — is gone, because an agent's copy carries no refresh token (operator decision,
     * 2026-09-26). Rotation is the same least-recently-used order the key pool uses.
     *
     * @return the member with its sign-in file as {@code apiKey}, or empty when no identified seat is
     *     enabled, unrefused and not resting. The caller reports that as one refusal.
     */
    public Optional<PoolMember> selectSubscription(String harness) {
        String sql = """
                UPDATE harness_credential
                   SET last_used_at = now(), updated_at = now()
                 WHERE id = (
                       SELECT id FROM harness_credential
                        WHERE enabled
                          AND auth_mode = 'SUBSCRIPTION'
                          AND type = ?
                          AND rejected_at IS NULL
                          AND (rate_limited_until IS NULL OR rate_limited_until <= now())
                          -- A seat whose account is unknown could be a second seat on one account.
                          AND account_ref IS NOT NULL
                        ORDER BY exhausted_at NULLS FIRST, last_used_at NULLS FIRST
                        -- FOR UPDATE, not SKIP LOCKED: a seat is shared, so a dispatch picking it at the
                        -- same moment is no reason to refuse this one — it waits a moment instead. The lock
                        -- is what makes the wait re-check the row: a seat switched off meanwhile is not
                        -- returned (review of PR #178).
                        LIMIT 1
                        FOR UPDATE)
                RETURNING id, label, type, base_url, api_key
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, harness);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(decrypt(rs.getObject("id", UUID.class), rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential pool could not be read", e);
        }
    }

    /** How a member pays: {@code API_KEY} or {@code SUBSCRIPTION}. Empty for an unknown id. */
    public Optional<String> authModeOf(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT auth_mode FROM harness_credential WHERE id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential pool could not be read", e);
        }
    }

    /** Whether any enabled, unrejected seat is signed in for this harness — the question a build setup asks. */
    public boolean hasSubscription(String harness) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM harness_credential
                 WHERE enabled AND auth_mode = 'SUBSCRIPTION' AND type = ? AND rejected_at IS NULL
                   AND account_ref IS NOT NULL LIMIT 1
                """)) {
            ps.setString(1, harness);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential pool could not be read", e);
        }
    }

    private PoolMember decrypt(UUID id, ResultSet rs) throws SQLException {
        return new PoolMember(id, rs.getString("label"), rs.getString("type"), rs.getString("base_url"),
                encryption.decryptString(rs.getString("api_key"), aad(id)));
    }

    /**
     * Nothing was selectable: why, read for the kind the selection asked for. A resting key of another vendor is
     * no reason for this run to wait, so a pool with none of its kind answers {@code Empty}.
     */
    private Selection whyNothingIsAvailable(Optional<String> keyKind) {
        try (Connection c = dataSource.getConnection()) {
            return PoolHealth.read(c, keyKind).whyNothingIsAvailable();
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential pool could not be read", e);
        }
    }

    /**
     * The provider rate-limited this member; it comes back on its own.
     *
     * <p>{@code until} is the provider's own answer when it gave one. A null becomes a bounded
     * default computed by the DATABASE's clock, not this process's: every other timestamp on the row
     * comes from {@code now()}, and a feature whose promise is "capacity returns at a stated time"
     * must not state it against a second clock.
     *
     * <p>{@code exhausted_at} is stamped whether or not the member is currently selectable, since it
     * is the rotation order rather than the availability test.
     *
     * @return whether a member was actually marked. False for an unknown id AND for an
     *         already-refused member, whose CHECK forbids carrying both states — a caller that
     *         reported success for either would assert a rest that never happened.
     */
    public boolean markRateLimited(UUID id, Instant until) {
        boolean marked = update("""
                UPDATE harness_credential
                   SET rate_limited_until = COALESCE(?, now() + make_interval(secs => ?)),
                       exhausted_at = now(), updated_at = now()
                 WHERE id = ? AND rejected_at IS NULL
                """, id, until == null ? null : Timestamp.from(until), (double) defaultRateLimitSeconds) == 1;
        if (marked) {
            LOG.warnf("harness credential %s is rate limited; the pool will rotate past it", id);
        }
        return marked;
    }

    /**
     * The provider's own 429 rested this member: the same write as {@link #markRateLimited}, except that a rest still
     * running is never shortened. Seats are shared by concurrent runs, and a later run's limit whose newest numbers
     * name no believable reset must not cut a three-day rest to the default, nor an operator's longer rest.
     *
     * @return whether a member was marked, as {@link #markRateLimited}
     */
    public boolean markRateLimitedKeepingLonger(UUID id, Instant until) {
        try (Connection c = dataSource.getConnection()) {
            return markRateLimitedKeepingLonger(c, id, until);
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    private static final String REST_KEEPING_LONGER = """
            UPDATE harness_credential
               SET rate_limited_until = GREATEST(
                       CASE WHEN rate_limited_until > now() THEN rate_limited_until END,
                       COALESCE(?, now() + make_interval(secs => ?))),
                   exhausted_at = now(), updated_at = now()
             WHERE id = ? AND rejected_at IS NULL
            """;

    /**
     * {@link #markRateLimitedKeepingLonger(UUID, Instant)} on the caller's connection, so the rest commits or rolls
     * back with the caller's own write ({@link SeatRestClaims}: a run's claim on its rest).
     */
    public boolean markRateLimitedKeepingLonger(Connection c, UUID id, Instant until) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(REST_KEEPING_LONGER)) {
            ps.setObject(1, until == null ? null : Timestamp.from(until));
            ps.setObject(2, (double) defaultRateLimitSeconds);
            ps.setObject(3, id);
            boolean marked = ps.executeUpdate() == 1;
            if (marked) {
                LOG.warnf("harness credential %s is rate limited; the pool will rotate past it", id);
            }
            return marked;
        }
    }

    /**
     * The provider refused this member. Nothing but an operator brings it back.
     *
     * <p>No expiry, on purpose. A key that was refused will be refused again, so a pool that retried
     * it would spend one request per run rediscovering that — and the runs it burns are paid ones.
     */
    public boolean markRejected(UUID id) {
        boolean marked = update("""
                UPDATE harness_credential
                   SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(),
                       updated_at = now()
                 WHERE id = ? AND rejected_at IS NULL
                """, id) == 1;
        if (marked) {
            LOG.errorf("harness credential %s was refused and is out of the pool until an operator"
                    + " replaces or clears it", id);
        }
        return marked;
    }

    /** An operator says the key works again — a rotated secret, or restored credit. */
    public boolean clearRejection(UUID id) {
        return update("""
                UPDATE harness_credential
                   SET rejected_at = NULL, rate_limited_until = NULL, updated_at = now()
                 WHERE id = ? AND rejected_at IS NOT NULL
                """, id) == 1;
    }

    /**
     * What the settings surface shows. Never carries the key.
     *
     * @param authMode {@code API_KEY} or {@code SUBSCRIPTION}, so the screen can say which kind a row is.
     * @param identified false for a seat whose account is unknown: it is never used until signed in again.
     */
    public record MemberView(UUID id, String label, String type, String baseUrl, boolean enabled,
                             Instant rateLimitedUntil, Instant rejectedAt, Instant lastUsedAt,
                             String authMode, boolean identified) {
    }

    public List<MemberView> list() {
        String sql = """
                SELECT id, label, type, base_url, enabled, rate_limited_until, rejected_at, last_used_at,
                       auth_mode, auth_mode <> 'SUBSCRIPTION' OR account_ref IS NOT NULL AS identified
                  FROM harness_credential WHERE erased_at IS NULL ORDER BY label
                """;
        List<MemberView> members = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                members.add(new MemberView(rs.getObject("id", UUID.class), rs.getString("label"),
                        rs.getString("type"), rs.getString("base_url"), rs.getBoolean("enabled"),
                        instant(rs, "rate_limited_until"), instant(rs, "rejected_at"),
                        instant(rs, "last_used_at"), rs.getString("auth_mode"), rs.getBoolean("identified")));
            }
            return members;
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential pool could not be listed", e);
        }
    }

    /** Raised when a label is already taken, so the caller can answer 409 rather than 500. */
    public static class DuplicateLabelException extends IllegalStateException {
        DuplicateLabelException(String label, Throwable cause) {
            super("a harness credential named \"" + label + "\" already exists", cause);
        }
    }

    /**
     * Add a member. The key is Tink-encrypted with its AAD bound to the row, like every registry.
     *
     * @throws DuplicateLabelException when the label is taken. The unique label is load-bearing — the
     *         migration's own reasoning is that "which key is dead" is unanswerable when two are
     *         called the same — so the collision needs an answer an operator can act on.
     */
    public MemberView add(String label, String type, String baseUrl, String apiKey) {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO harness_credential (id, label, type, base_url, api_key)
                     VALUES (?, ?, ?, ?, ?)
                     """)) {
            ps.setObject(1, id);
            ps.setString(2, label);
            ps.setString(3, type);
            ps.setString(4, baseUrl);
            ps.setString(5, encryption.encryptString(apiKey, aad(id)));
            ps.executeUpdate();
            return new MemberView(id, label, type, baseUrl, true, null, null, null, "API_KEY", true);
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new DuplicateLabelException(label, e);
            }
            throw new IllegalStateException("The harness credential could not be added", e);
        }
    }

    /**
     * Whether a label is already taken, on the caller's own connection.
     *
     * <p>Needed by the sign-in, which must refuse a duplicate BEFORE it starts a container and sends a
     * person to their phone. Finding out afterwards means a completed sign-in with nowhere to go.
     */
    public boolean hasLabel(Connection c, String label) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM harness_credential WHERE label = ? AND erased_at IS NULL")) {
            ps.setString(1, label);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /**
     * Store a completed subscription sign-in as a pool member (M3.5 part F).
     *
     * <p>On the caller's connection, so the member and the sign-in row that produced it commit
     * together: a member with no sign-in to explain it, or a sign-in claiming a member that does not
     * exist, are both states nothing could repair afterwards.
     *
     * <p>{@code base_url} is empty. A subscription has no endpoint to override — the CLI knows where to
     * go — and inventing one would put a value in a column that something later reads as configuration.
     *
     * @param body the whole sign-in file, opaque to this system and encrypted here like any secret
     * @return the new member's id
     */
    public UUID addSubscription(Connection c, String label, String type, String body) throws SQLException {
        HarnessRefusals.requireSubscriptionAllowed(type);
        String account = SignInFiles.accountOf(body)
                .orElseThrow(() -> new IllegalArgumentException("subscription_unidentified"));
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_credential (id, label, type, base_url, api_key, auth_mode, account_ref)
                VALUES (?, ?, ?, '', ?, 'SUBSCRIPTION', ?)
                """)) {
            ps.setObject(1, id);
            ps.setString(2, label);
            ps.setString(3, type);
            ps.setString(4, encryption.encryptString(body, aad(id)));
            ps.setString(5, account);
            ps.executeUpdate();
        }
        return id;
    }

    /** The enabled seat already signed in to this account, locked for the caller's transaction. */
    public Optional<UUID> seatFor(Connection c, String type, String account) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id FROM harness_credential
                 WHERE auth_mode = 'SUBSCRIPTION' AND enabled AND type = ? AND account_ref = ?
                   FOR UPDATE
                """)) {
            ps.setString(1, type);
            ps.setString(2, account);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getObject("id", UUID.class)) : Optional.empty();
            }
        }
    }

    /**
     * A new sign-in to an account that already has a seat replaces that seat's file rather than adding a
     * second seat — which is also how a seat whose access token expired is signed in again. A refusal the
     * old file earned is cleared: the new file has not been refused. A build already running keeps its
     * own copy.
     */
    public void replaceSubscription(Connection c, UUID id, String body) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential SET api_key = ?, rejected_at = NULL, updated_at = now() WHERE id = ?
                """)) {
            ps.setString(1, encryption.encryptString(body, aad(id)));
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    /**
     * A seat's whole sign-in file as the renewal reads it, with the ciphertext it was read under so the
     * store can tell whether the seat changed meanwhile. {@code toString} names only the id: the file holds
     * the refresh token.
     */
    record StoredSeat(UUID id, String ciphertext, String file) {
        @Override
        public String toString() {
            return "StoredSeat[" + id + "]";
        }
    }

    /**
     * Every enabled seat of this harness, refused ones included, with its refresh token — for the renewal
     * only, never for a run. A refused seat is read too: one refused because its access token expired is
     * exactly the seat a renewal brings back. A file that cannot be decrypted is left out; dispatch
     * already retires it.
     */
    List<StoredSeat> seatsToRenew(String harness) {
        List<StoredSeat> seats = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT id, api_key FROM harness_credential
                 WHERE auth_mode = 'SUBSCRIPTION' AND type = ? AND enabled AND erased_at IS NULL AND api_key IS NOT NULL
                """)) {
            ps.setString(1, harness);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = rs.getObject("id", UUID.class);
                    String ciphertext = rs.getString("api_key");
                    try {
                        seats.add(new StoredSeat(id, ciphertext, encryption.decryptString(ciphertext, aad(id))));
                    } catch (IllegalStateException undecryptable) {
                        LOG.warnf("seat %s could not be decrypted, so it is not renewed", id);
                    }
                }
            }
            return seats;
        } catch (SQLException e) {
            throw new IllegalStateException("The seats of " + harness + " could not be read for renewal", e);
        }
    }

    /**
     * Stores a renewed sign-in, unless the seat changed after it was read — signed in again, switched off
     * or erased. The newer state then wins and the renewal is dropped. A refusal is cleared: the vendor
     * has just accepted this sign-in.
     *
     * @return whether the renewal was stored
     */
    /**
     * Takes a seat out of use because the vendor refused to renew the sign-in that was read — only while the seat
     * still holds that sign-in. A sign-in stored meanwhile is newer than the refusal (review of PR #184, M-4).
     *
     * @return whether the seat was marked refused now
     */
    boolean rejectRenewal(StoredSeat read) {
        return update("""
                UPDATE harness_credential
                   SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(), updated_at = now()
                 WHERE api_key = ? AND rejected_at IS NULL AND id = ?
                """, read.id(), read.ciphertext()) == 1;
    }

    boolean storeRenewal(StoredSeat read, String renewedFile) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential SET api_key = ?, rejected_at = NULL, updated_at = now()
                 WHERE id = ? AND api_key = ? AND enabled AND erased_at IS NULL
                """)) {
            ps.setString(1, encryption.encryptString(renewedFile, aad(read.id())));
            ps.setObject(2, read.id());
            ps.setString(3, read.ciphertext());
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("The renewal of seat " + read.id() + " could not be stored", e);
        }
    }

    /**
     * Fills the account of every seat stored before accounts were recorded, from its own file. The newest
     * seat of an account keeps it; older seats of the same account are switched off, because one account
     * has one seat. A file that names no account, or cannot be read, stays unidentified and is never used.
     *
     * <p>One transaction under an advisory lock, taken BEFORE the unidentified seats are read: two
     * orchestrators starting together would otherwise both read the same seat, and the second would find
     * the first's work and switch that very seat off as its own duplicate (review of PR #178). Under the
     * lock the second reads after the first commits, and finds nothing left to identify.
     *
     * @return how many seats were switched off as duplicates
     */
    public int identifySeats() {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int switchedOff = identifySeats(c);
                c.commit();
                if (switchedOff > 0) {
                    LOG.warnf("%d subscription seat(s) were switched off: another seat is signed in to the same"
                            + " account", switchedOff);
                }
                return switchedOff;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Subscription seats could not be identified", e);
        }
    }

    /** Any constant shared by every orchestrator; it names this one piece of startup work. */
    static final long IDENTIFY_LOCK = 0x5EA7_1D_E7L;

    private int identifySeats(Connection c) throws SQLException {
        try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            lock.setLong(1, IDENTIFY_LOCK);
            lock.execute();
        }
        int switchedOff = 0;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, type, api_key FROM harness_credential
                 WHERE auth_mode = 'SUBSCRIPTION' AND account_ref IS NULL AND erased_at IS NULL ORDER BY updated_at DESC
                """); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID id = rs.getObject("id", UUID.class);
                Optional<String> account;
                try {
                    account = SignInFiles.accountOf(encryption.decryptString(rs.getString("api_key"), aad(id)));
                } catch (RuntimeException unreadable) {
                    LOG.warnf("subscription seat %s could not be read to find its account; it stays unused", id);
                    continue;
                }
                if (account.isEmpty()) continue;
                boolean duplicate = seatFor(c, rs.getString("type"), account.orElseThrow()).isPresent();
                try (PreparedStatement set = c.prepareStatement(
                        "UPDATE harness_credential SET account_ref = ?, enabled = enabled AND NOT ? WHERE id = ?")) {
                    set.setString(1, account.orElseThrow());
                    set.setBoolean(2, duplicate);
                    set.setObject(3, id);
                    set.executeUpdate();
                }
                if (duplicate) switchedOff++;
            }
        }
        return switchedOff;
    }

    void identifyOnStart(@jakarta.enterprise.event.Observes io.quarkus.runtime.StartupEvent started) {
        identifySeats();
    }

    /** Raised when an enabled seat already uses this account, so the caller can answer 409. */
    public static class SeatTakenException extends IllegalStateException {
        SeatTakenException(UUID id, Throwable cause) {
            super("another enabled seat is signed in to the same account as " + id, cause);
        }
    }

    /**
     * Take a member out of rotation, keeping the row.
     *
     * <p>Disabled rather than deleted because a {@code factory_run} row references it: the foreign
     * key has no {@code ON DELETE}, so a hard delete is REFUSED rather than cascaded, and the row a
     * finished run's attribution points at stays where it is.
     *
     * <p>The ciphertext stays too. Disabling is not revocation — a leaked key has to be revoked at
     * the vendor, and nothing here can do that.
     */
    public boolean remove(UUID id) {
        return update("UPDATE harness_credential SET enabled = FALSE, updated_at = now() WHERE id = ?",
                id) == 1;
    }

    /** What {@link #delete} did. */
    public enum Deletion {
        /** No run used it, so the row is gone. */
        DELETED,
        /** A run used it: its secret is erased and it is hidden, but the row stays so the run can name it. */
        ERASED,
        /** It is still switched on. Switch it off first, so no build is picking it while it goes. */
        STILL_ON,
        NOT_FOUND
    }

    /**
     * Delete a switched-off member (operator feedback, 2026-09-27).
     *
     * <p>Switching off was the only way to remove one, and it kept the key or the person's sign-in file
     * stored for ever. A member no run used is now deleted outright. One a run used cannot be — the run's
     * attribution points at it — so its secret is erased and it leaves the pool screen, keeping only the
     * name a finished run shows. Either way the secret is gone.
     */
    public Deletion delete(UUID id) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                Deletion outcome = delete(c, id);
                c.commit();
                return outcome;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be deleted", e);
        }
    }

    private Deletion delete(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT enabled FROM harness_credential WHERE id = ? AND erased_at IS NULL FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Deletion.NOT_FOUND;
                if (rs.getBoolean("enabled")) return Deletion.STILL_ON;
            }
        }
        // Used by a run, or picked lately: a dispatch picks a member and registers its run a moment later,
        // outside one transaction, so a member picked in the last hour may be about to be named by a run
        // not written yet. Erasing keeps the row that run will point at; deleting would fail its insert.
        boolean used;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT EXISTS (SELECT 1 FROM factory_run WHERE harness_credential_id = ?)
                    OR EXISTS (SELECT 1 FROM harness_credential WHERE id = ? AND last_used_at > now() - interval '1 hour')
                """)) {
            ps.setObject(1, id);
            ps.setObject(2, id);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); used = rs.getBoolean(1); }
        }
        if (used) {
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE harness_credential SET api_key = NULL, account_ref = NULL, erased_at = now(), updated_at = now(),
                           usage_observed_at = NULL, usage_numbers = NULL
                     WHERE id = ?
                    """)) {
                ps.setObject(1, id);
                ps.executeUpdate();
            }
            return Deletion.ERASED;
        }
        // The sign-in that produced a seat is history; it keeps its row and forgets the member.
        try (PreparedStatement ps = c.prepareStatement("UPDATE harness_sign_in SET credential_id = NULL WHERE credential_id = ?")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM harness_credential WHERE id = ?")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
        return Deletion.DELETED;
    }

    /** Bring a disabled member back, because disabling is not deletion and must not be one-way. */
    public boolean enable(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE harness_credential SET enabled = TRUE, updated_at = now() WHERE id = ? AND NOT enabled AND erased_at IS NULL")) {
            ps.setObject(1, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            // One seat per account: switching a second seat of an account back on is refused by name.
            if ("23505".equals(e.getSQLState())) {
                throw new SeatTakenException(id, e);
            }
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    /** What the vendor last reported about a seat, and when it was observed. */
    public record StoredUsage(Instant observedAt, Map<String, Double> numbers) {
    }

    /**
     * Keep a seat's reported numbers. An older observation never replaces a newer one, because reports
     * from two runs can arrive out of order.
     *
     * @return whether the row changed
     */
    public boolean recordUsage(UUID id, Instant observedAt, Map<String, Double> numbers) {
        Timestamp at = Timestamp.from(observedAt);
        return update("""
                UPDATE harness_credential
                   SET usage_observed_at = ?, usage_numbers = CAST(? AS JSONB)
                 WHERE erased_at IS NULL AND (usage_observed_at IS NULL OR usage_observed_at <= ?) AND id = ?
                """, id, at, json(numbers), at) == 1;
    }

    private static String json(Map<String, Double> numbers) {
        try {
            return JSON.writeValueAsString(numbers);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seat's usage numbers could not be written", e);
        }
    }

    private static Map<String, Double> numbers(String json) {
        if (json == null) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, NUMBERS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seat's usage numbers could not be read", e);
        }
    }

    /** The seat's last report, or empty when none arrived. */
    public Optional<StoredUsage> usageOf(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT usage_observed_at, CAST(usage_numbers AS TEXT) AS usage_numbers
                  FROM harness_credential WHERE id = ? AND usage_observed_at IS NOT NULL
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new StoredUsage(instant(rs, "usage_observed_at"),
                        numbers(rs.getString("usage_numbers")))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The usage of harness credential " + id + " could not be read", e);
        }
    }

    /** A seat's name and the time it is resting until, if it rests now. */
    public record SeatRest(String label, String type, Instant restingUntil) {
    }

    /** The rest of a seat; empty for an API key or an unknown id. */
    public Optional<SeatRest> seatRest(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT label, type,
                       CASE WHEN rejected_at IS NULL AND rate_limited_until > now() THEN rate_limited_until END AS resting_until
                  FROM harness_credential WHERE id = ? AND auth_mode = 'SUBSCRIPTION'
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new SeatRest(rs.getString("label"), rs.getString("type"),
                        instant(rs, "resting_until"))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The rest of harness credential " + id + " could not be read", e);
        }
    }

    /** How many seats of this harness can serve a run, how many rest and when the first returns. */
    public PoolHealth seatHealth(String harness) {
        try (Connection c = dataSource.getConnection()) {
            return PoolHealth.readSeats(c, harness);
        } catch (SQLException e) {
            throw new IllegalStateException("The seats of " + harness + " could not be read", e);
        }
    }

    /** One seat as the usage screen shows it. Carries neither the sign-in file nor the account. */
    public record SeatUsage(UUID id, String label, String type, boolean enabled, boolean identified,
                            Instant rateLimitedUntil, Instant rejectedAt, Instant lastUsedAt,
                            Instant usageObservedAt, Map<String, Double> usageNumbers) {
    }

    public List<SeatUsage> seatUsage() {
        String sql = """
                SELECT id, label, type, enabled, account_ref IS NOT NULL AS identified, rate_limited_until,
                       rejected_at, last_used_at, usage_observed_at, CAST(usage_numbers AS TEXT) AS usage_numbers
                  FROM harness_credential
                 WHERE auth_mode = 'SUBSCRIPTION' AND erased_at IS NULL ORDER BY label
                """;
        List<SeatUsage> seats = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                seats.add(new SeatUsage(rs.getObject("id", UUID.class), rs.getString("label"),
                        rs.getString("type"), rs.getBoolean("enabled"), rs.getBoolean("identified"),
                        instant(rs, "rate_limited_until"), instant(rs, "rejected_at"),
                        instant(rs, "last_used_at"), instant(rs, "usage_observed_at"),
                        numbers(rs.getString("usage_numbers"))));
            }
            return seats;
        } catch (SQLException e) {
            throw new IllegalStateException("The seats could not be listed", e);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    /**
     * Apply one statement whose id is bound LAST.
     *
     * <p>Every statement here ends in {@code WHERE id = ?}, so the id is named once and bound once.
     * It used to be passed twice — for the error message and again as a parameter — which a reader
     * had to open this method to discover, and whose failure mode is a runtime "no value specified
     * for parameter 1" in the code that decides which key is marked dead.
     */
    private int update(String sql, UUID id, Object... leadingParams) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < leadingParams.length; i++) {
                ps.setObject(i + 1, leadingParams[i]);
            }
            ps.setObject(leadingParams.length + 1, id);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    private static String aad(UUID id) {
        return "harness-credential:" + id;
    }
}
