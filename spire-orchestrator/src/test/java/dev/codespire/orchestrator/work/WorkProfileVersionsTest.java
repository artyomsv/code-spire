package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.repository.RepositoryInput;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/** The fixture's repository pins version 1 of the fixture's profile as its ceiling and on {@link #LABEL}, at revision 1. */
@QuarkusTest
class WorkProfileVersionsTest extends WorkFixture {
    static final String OTHER_LABEL = "TEST-other-label";
    static final String VERSIONS = "/api/work-policy/profiles/versions";
    @Inject WorkProfileVersions versions;
    WorkPolicy.Profile first;

    @BeforeEach void readTheFirstVersion() { first = policies.get(repository).ceiling(); }

    WorkPolicy.Profile version(long number) {
        return new WorkPolicy.Profile(profile, first.name(), number, first.precedence(), first.modes(), first.limits());
    }
    WorkPolicyRegistry.Pin pin(UUID id, long number) { return new WorkPolicyRegistry.Pin(id, number); }
    WorkProfileVersions.Target target(UUID id, long revision) { return new WorkProfileVersions.Target(id, revision); }
    WorkProfileVersions.Result create(long number, WorkProfileVersions.Target... targets) {
        return versions.create(new WorkProfileVersions.Creation(version(number), List.of(targets)));
    }
    WorkProfileVersions.Result move(long number, WorkProfileVersions.Target... targets) {
        return versions.move(profile, new WorkProfileVersions.Move(number, List.of(targets)));
    }

    /** Another profile, at version 1. */
    UUID anotherProfile() {
        UUID id = UUID.randomUUID();
        extraProfiles.add(id);
        policies.createVersion(new WorkPolicy.Profile(id, "TEST-profile-" + id, 1, Math.abs(id.hashCode() % 1000000000), first.modes()));
        return id;
    }
    /** Another repository, with no policy yet. */
    UUID bareRepository() {
        UUID id = repositories.create(new RepositoryInput("github", forge.baseUrl(), "TEST-work", "TEST-" + UUID.randomUUID(),
                true, null, account)).id();
        extraRepositories.add(id);
        return id;
    }
    /** Another repository that uses the fixture's profile at version 1, at revision 1. */
    UUID anotherRepository() {
        UUID id = bareRepository();
        policies.save(id, new WorkPolicyRegistry.Input(0, pin(profile, 1), Map.of(LABEL, pin(profile, 1))));
        return id;
    }

    void assertRefused(String reason, Runnable action) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, action::run);
        assertEquals(reason, refused.getMessage());
    }
    void assertUnchanged(UUID id) {
        WorkPolicyRegistry.Policy policy = policies.get(id);
        assertEquals(1, policy.revision());
        assertEquals(1, policy.ceiling().version());
        assertEquals(1, policy.mappings().get(LABEL).version());
    }
    long storedVersions() throws Exception {
        return count("SELECT count(*) FROM autonomy_profile_version WHERE profile_id=?", profile);
    }

    @Test void theCeilingAndTheLabelsMoveAndTheRevisionGoesUpByOne() {
        WorkProfileVersions.Result result = create(2, target(repository, 1));

        WorkPolicyRegistry.Policy policy = policies.get(repository);
        assertEquals(2, policy.ceiling().version());
        assertEquals(2, policy.mappings().get(LABEL).version());
        assertEquals(2, policy.revision());
        assertEquals(policy.ceiling(), result.profile());
        assertEquals(List.of(new WorkProfileVersions.Moved(repository, policy)), result.moved());
    }

    @Test void thePinsOfAnotherProfileStay() {
        UUID other = anotherProfile();
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin(other, 1), Map.of(LABEL, pin(profile, 1), OTHER_LABEL, pin(other, 1))));

        create(2, target(repository, 2));

        WorkPolicyRegistry.Policy policy = policies.get(repository);
        assertEquals(pin(other, 1), pin(policy.ceiling().id(), policy.ceiling().version()));
        WorkPolicy.Profile untouched = policy.mappings().get(OTHER_LABEL);
        assertEquals(pin(other, 1), pin(untouched.id(), untouched.version()));
        assertEquals(2, policy.mappings().get(LABEL).version());
        // Only a label moved here, and the revision still goes up.
        assertEquals(3, policy.revision());
    }

    @Test void aRepositoryWithTwoOlderVersionsMovesWhole() {
        create(2);
        policies.save(repository, new WorkPolicyRegistry.Input(1, pin(profile, 1), Map.of(LABEL, pin(profile, 2), OTHER_LABEL, pin(profile, 1))));

        create(3, target(repository, 2));

        WorkPolicyRegistry.Policy policy = policies.get(repository);
        assertEquals(3, policy.ceiling().version());
        assertEquals(3, policy.mappings().get(LABEL).version());
        assertEquals(3, policy.mappings().get(OTHER_LABEL).version());
        assertEquals(3, policy.revision());
    }

    @Test void oneStaleRevisionLeavesNoVersionAndNoMove() throws Exception {
        UUID other = anotherRepository();

        assertRefused("Policy changed; reload it", () -> create(2, target(repository, 1), target(other, 7)));
        assertRefused("Policy changed; reload it", () -> create(2, target(repository, 7), target(other, 1)));

        assertEquals(1, storedVersions());
        assertUnchanged(repository);
        assertUnchanged(other);
    }

    @Test void aRepositoryThatIsNotNamedStays() {
        UUID other = anotherRepository();

        WorkProfileVersions.Result result = create(2, target(repository, 1));

        assertEquals(1, result.moved().size());
        assertEquals(2, policies.get(repository).ceiling().version());
        assertUnchanged(other);
    }

    @Test void createWithNoRepositoriesLeavesEveryPin() {
        assertEquals(List.of(), create(2).moved());
        assertEquals(List.of(), versions.create(new WorkProfileVersions.Creation(version(3), null)).moved());
        assertUnchanged(repository);
    }

    @Test void repositoriesMoveToTheNewestVersionThatExists() {
        UUID other = anotherRepository();
        create(2);

        WorkProfileVersions.Result result = move(2, target(repository, 1), target(other, 1));

        assertEquals(2, result.profile().version());
        assertEquals(Set.of(repository, other), Set.of(result.moved().get(0).repositoryId(), result.moved().get(1).repositoryId()));
        for (UUID id : List.of(repository, other)) {
            assertEquals(2, policies.get(id).ceiling().version());
            assertEquals(2, policies.get(id).revision());
        }
    }

    @Test void aVersionThatIsNotTheNewestIsRefused() throws Exception {
        create(2);
        create(4);
        String refusal = "A newer version of this profile exists; reload it";

        assertRefused(refusal, () -> move(2, target(repository, 1)));
        // A number that was skipped can still be created, but no repository may move to it.
        assertRefused(refusal, () -> create(3, target(repository, 1)));

        assertEquals(3, storedVersions());
        assertUnchanged(repository);
    }

    @Test void aVersionThatDoesNotExistIsRefused() throws Exception {
        assertRefused("Profile version is missing or deleted", () -> move(2, target(repository, 1)));
        assertRefused("Profile version is missing or deleted", () -> versions.move(UUID.randomUUID(),
                new WorkProfileVersions.Move(1, List.of(target(repository, 1)))));
        create(2);
        create(4);
        // Below the newest, and still no version: there is nothing to reload.
        assertRefused("Profile version is missing or deleted", () -> move(3, target(repository, 1)));
        assertRefused("Profile version is missing or deleted", () -> move(0, target(repository, 1)));
        execute("UPDATE autonomy_profile SET deleted=true WHERE id=?", profile);
        assertThrows(IllegalArgumentException.class, () -> move(2, target(repository, 1)));
        execute("UPDATE autonomy_profile SET deleted=false WHERE id=?", profile);
        assertUnchanged(repository);
    }

    @Test void aSecondIdenticalRequestIsRefused() throws Exception {
        create(2, target(repository, 1));

        assertRefused("Policy changed; reload it", () -> create(2, target(repository, 1)));
        assertRefused("Policy changed; reload it", () -> move(2, target(repository, 1)));

        assertEquals(2, storedVersions());
        assertEquals(2, policies.get(repository).revision());
    }

    @Test void aRepositoryWithNothingToMoveIsRefusedAndTheOneBeforeItRollsBack() throws Exception {
        String refusal = "A repository does not use an older version of this profile; reload it";
        // PostgreSQL orders a UUID by its bytes, as its text sorts. The refusal must come second, after an update was made.
        List<UUID> inOrder = java.util.stream.Stream.of(bareRepository(), bareRepository()).sorted(Comparator.comparing(UUID::toString)).toList();
        UUID movedFirst = inOrder.get(0), refusedSecond = inOrder.get(1);
        policies.save(movedFirst, new WorkPolicyRegistry.Input(0, pin(profile, 1), Map.of(LABEL, pin(profile, 1))));

        assertRefused(refusal, () -> create(2, target(movedFirst, 1), target(refusedSecond, 0)));
        assertEquals(1, storedVersions());
        assertUnchanged(movedFirst);

        create(2, target(repository, 1));
        assertRefused(refusal, () -> move(2, target(repository, 2)));
        assertEquals(2, policies.get(repository).revision());
    }

    @Test void anIncompleteListOfRepositoriesIsRefused() throws Exception {
        create(2);
        assertRefused("A repository is named twice", () -> move(2, target(repository, 1), target(repository, 1)));
        assertRefused("A repository id is required", () -> move(2, target(null, 1)));
        assertRefused("A repository id is required", () -> versions.move(profile,
                new WorkProfileVersions.Move(2, Collections.singletonList(null))));
        assertRefused("Repository not registered", () -> move(2, target(repository, 1), target(UUID.randomUUID(), 1)));
        assertRefused("Name at least one repository to move", () -> move(2));
        assertRefused("Name at least one repository to move", () -> versions.move(profile, new WorkProfileVersions.Move(2, null)));
        assertRefused("A repository is named twice", () -> create(3, target(repository, 1), target(repository, 1)));
        assertRefused("A profile is required", () -> versions.create(new WorkProfileVersions.Creation(null, List.of())));
        assertEquals(2, storedVersions());
        assertUnchanged(repository);
    }

    @Test void anInvalidProtectedPathIsRefusedWithoutItsValue() {
        dev.codespire.contract.work.WorkPolicyLimits was = first.limits();
        dev.codespire.contract.work.WorkPolicyLimits invalid = new dev.codespire.contract.work.WorkPolicyLimits(was.gateTtlSeconds(), was.maxRunsPerItem(),
                was.maxStepsPerPlan(), was.maxWallClockSeconds(), was.maxCostMillicents(), was.maxCallsPerItem(), Set.of("TEST-private{value}"));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> versions.create(new WorkProfileVersions.Creation(
                new WorkPolicy.Profile(profile, first.name(), 2, first.precedence(), first.modes(), invalid), List.of())));

        assertTrue(refused.getMessage().startsWith("A protected path is not valid"), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-private"), refused.getMessage());
    }

    String json(Object body) throws Exception { return mapper.writeValueAsString(body); }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void theEndpointCreatesAVersionAndMovesTheRepository() throws Exception {
        String body = json(new WorkProfileVersions.Creation(version(2), List.of(target(repository, 1))));

        given().contentType("application/json").body(body).post(VERSIONS).then().statusCode(201)
                .body("profile.version", is(2)).body("moved.size()", is(1))
                .body("moved[0].repositoryId", is(repository.toString()))
                .body("moved[0].policy.revision", is(2)).body("moved[0].policy.ceiling.version", is(2));

        given().contentType("application/json").body(body).post(VERSIONS).then().statusCode(400)
                .body(is("Policy changed; reload it"));
    }

    @Test @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void theEndpointMovesTheRepositoryToAnExistingVersion() throws Exception {
        create(2);
        String path = "/api/work-policy/profiles/" + profile + "/moves";

        given().contentType("application/json").body(json(new WorkProfileVersions.Move(1, List.of(target(repository, 1)))))
                .post(path).then().statusCode(400).body(is("A newer version of this profile exists; reload it"));
        given().contentType("application/json").body(json(new WorkProfileVersions.Move(2, List.of(target(repository, 1)))))
                .post(path).then().statusCode(200).body("profile.version", is(2)).body("moved[0].policy.revision", is(2));
    }
}
