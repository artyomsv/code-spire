package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Creates a version of a profile and moves repositories to it, in one transaction: a refusal leaves no version and no
 * move. Only the repositories in the request move, each at the policy revision that the operator saw.
 */
@ApplicationScoped
public class WorkProfileVersions {
    private static final String NOT_NEWEST = "A newer version of this profile exists; reload it";
    private static final String MISSING = "Profile version is missing or deleted";

    @Inject DataSource dataSource;
    @Inject WorkPolicyRegistry registry;

    /** One repository to move, with the policy revision that the operator saw. */
    public record Target(UUID repositoryId, long revision) {}
    public record Creation(WorkPolicy.Profile profile, List<Target> repositories) {}
    public record Move(long version, List<Target> repositories) {}
    public record Moved(UUID repositoryId, WorkPolicyRegistry.Policy policy) {}
    public record Result(WorkPolicy.Profile profile, List<Moved> moved) {}

    /** Creates the version. With no repositories every pin stays, as with {@link WorkPolicyRegistry#createVersion}. */
    @Transactional
    public Result create(Creation creation) {
        if (creation == null || creation.profile() == null) throw new IllegalArgumentException("A profile is required");
        Map<UUID, Long> revisions = revisions(creation.repositories());
        WorkPolicyRegistry.Pin pin = new WorkPolicyRegistry.Pin(creation.profile().id(), creation.profile().version());
        try (Connection c = dataSource.getConnection()) {
            Map<UUID, WorkPolicyRegistry.Policy> policies = lock(c, revisions);
            registry.createVersion(creation.profile());
            return new Result(registry.profile(c, pin), policies.isEmpty() ? List.of() : moveAll(c, policies, pin));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Moves repositories to the newest version of a profile, which exists already. */
    @Transactional
    public Result move(UUID profileId, Move move) {
        if (move == null || move.repositories() == null || move.repositories().isEmpty())
            throw new IllegalArgumentException("Name at least one repository to move");
        Map<UUID, Long> revisions = revisions(move.repositories());
        WorkPolicyRegistry.Pin pin = new WorkPolicyRegistry.Pin(profileId, move.version());
        try (Connection c = dataSource.getConnection()) {
            Map<UUID, WorkPolicyRegistry.Policy> policies = lock(c, revisions);
            List<Moved> moved = moveAll(c, policies, pin);
            return new Result(registry.profile(c, pin), moved);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static Map<UUID, Long> revisions(List<Target> targets) {
        Map<UUID, Long> revisions = new HashMap<>();
        if (targets == null) return revisions;
        for (Target target : targets) {
            if (target == null || target.repositoryId() == null) throw new IllegalArgumentException("A repository id is required");
            if (revisions.put(target.repositoryId(), target.revision()) != null)
                throw new IllegalArgumentException("A repository is named twice");
        }
        return revisions;
    }

    /** Locks the repositories in id order, then their policies, as {@link WorkPolicyRegistry#save} does for one. */
    private Map<UUID, WorkPolicyRegistry.Policy> lock(Connection c, Map<UUID, Long> revisions) throws SQLException {
        Map<UUID, WorkPolicyRegistry.Policy> policies = new LinkedHashMap<>();
        for (UUID repository : lockRepositories(c, revisions)) {
            WorkPolicyRegistry.Policy policy = registry.get(c, repository, true);
            if (policy.revision() != revisions.get(repository)) throw new IllegalArgumentException("Policy changed; reload it");
            policies.put(repository, policy);
        }
        return policies;
    }

    private static List<UUID> lockRepositories(Connection c, Map<UUID, Long> revisions) throws SQLException {
        List<UUID> locked = new ArrayList<>();
        if (revisions.isEmpty()) return locked;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM repository WHERE id = ANY(?) ORDER BY id FOR UPDATE")) {
            ps.setArray(1, c.createArrayOf("uuid", revisions.keySet().toArray()));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) locked.add(rs.getObject(1, UUID.class)); }
        }
        if (locked.size() != revisions.size()) throw new IllegalArgumentException("Repository not registered");
        return locked;
    }

    private List<Moved> moveAll(Connection c, Map<UUID, WorkPolicyRegistry.Policy> policies, WorkPolicyRegistry.Pin pin) throws SQLException {
        requireNewest(c, pin);
        List<Moved> moved = new ArrayList<>();
        for (Map.Entry<UUID, WorkPolicyRegistry.Policy> entry : policies.entrySet()) {
            if (!usesOlder(entry.getValue(), pin))
                throw new IllegalArgumentException("A repository does not use an older version of this profile; reload it");
            movePins(c, entry.getKey(), pin);
            moved.add(new Moved(entry.getKey(), registry.get(c, entry.getKey(), false)));
        }
        return moved;
    }

    private static void requireNewest(Connection c, WorkPolicyRegistry.Pin pin) throws SQLException {
        // createVersion takes this lock too, so no version can appear before the commit.
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM autonomy_profile WHERE id=? AND NOT deleted FOR UPDATE")) {
            ps.setObject(1, pin.id());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException(MISSING);
            }
        }
        // A statement of its own: one that waited for the lock would still read the versions from before the wait.
        try (PreparedStatement ps = c.prepareStatement("SELECT max(version),bool_or(version=?) FROM autonomy_profile_version WHERE profile_id=?")) {
            ps.setLong(1, pin.version()); ps.setObject(2, pin.id());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                // Numbers may have gaps, so a lower number than the newest is not yet a version that exists.
                if (!rs.getBoolean(2)) throw new IllegalArgumentException(MISSING);
                if (pin.version() < rs.getLong(1)) throw new IllegalArgumentException(NOT_NEWEST);
            }
        }
    }

    private static boolean usesOlder(WorkPolicyRegistry.Policy policy, WorkPolicyRegistry.Pin pin) {
        return isOlder(policy.ceiling(), pin) || policy.mappings().values().stream().anyMatch(profile -> isOlder(profile, pin));
    }

    private static boolean isOlder(WorkPolicy.Profile profile, WorkPolicyRegistry.Pin pin) {
        return profile != null && profile.id().equals(pin.id()) && profile.version() < pin.version();
    }

    /** The revision goes up once, also when only a label moved: a changed label changes what the policy allows. */
    private static void movePins(Connection c, UUID repository, WorkPolicyRegistry.Pin pin) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_repository_policy SET revision=revision+1,
                    ceiling_version=CASE WHEN ceiling_id=? AND ceiling_version<? THEN ? ELSE ceiling_version END
                WHERE repository_id=?
                """)) {
            ps.setObject(1, pin.id()); ps.setLong(2, pin.version()); ps.setLong(3, pin.version()); ps.setObject(4, repository);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE work_label_mapping SET profile_version=? WHERE repository_id=? AND profile_id=? AND profile_version<?")) {
            ps.setLong(1, pin.version()); ps.setObject(2, repository); ps.setObject(3, pin.id()); ps.setLong(4, pin.version());
            ps.executeUpdate();
        }
    }
}
