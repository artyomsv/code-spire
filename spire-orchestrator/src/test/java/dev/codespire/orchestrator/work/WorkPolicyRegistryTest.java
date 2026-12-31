package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.work.WorkPolicyRegistry.Input;
import dev.codespire.orchestrator.work.WorkPolicyRegistry.Pin;
import dev.codespire.orchestrator.work.WorkPolicyRegistry.Policy;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkPolicyRegistryTest extends WorkFixture {
    WorkPolicy.Profile current() { return policies.get(repository).ceiling(); }
    WorkPolicyRegistry.Pin pin() { return new WorkPolicyRegistry.Pin(profile, 1); }

    @Test void anExistingVersionCannotBeOverwritten() throws Exception {
        assertThrows(SQLException.class, () -> execute(
                "UPDATE autonomy_profile_version SET definition='{}'::jsonb WHERE profile_id=?", profile));
        assertEquals("auto", current().modes().get(WorkPolicy.Phase.INTAKE));
    }

    @Test void aNewVersionCannotRenameItsIdentity() {
        WorkPolicy.Profile before = current();
        assertThrows(IllegalArgumentException.class, () -> policies.createVersion(new WorkPolicy.Profile(
                profile, "TEST-renamed", 2, before.precedence(), before.modes())));
        assertEquals(before, current());
    }

    @Test void aNewVersionCannotChangeIdentityPrecedence() {
        WorkPolicy.Profile before = current();
        assertThrows(IllegalArgumentException.class, () -> policies.createVersion(new WorkPolicy.Profile(
                profile, before.name(), 2, before.precedence() + 1, before.modes())));
    }

    @Test void operatorPrecedenceMustBeUnique() {
        UUID other = UUID.randomUUID(); extraProfiles.add(other);
        assertThrows(RuntimeException.class, () -> policies.createVersion(new WorkPolicy.Profile(
                other, "TEST-profile-" + other, 1, current().precedence(), current().modes())));
    }

    /** A plan cursor holds at most 50 steps, so no profile may ask for a longer plan than the build can run. */
    @Test void aStepLimitOverTheCursorIsRefused() {
        WorkPolicy.Profile before = current();
        dev.codespire.contract.work.WorkPolicyLimits was = before.limits();
        dev.codespire.contract.work.WorkPolicyLimits over = new dev.codespire.contract.work.WorkPolicyLimits(was.gateTtlSeconds(), was.maxRunsPerItem(),
                dev.codespire.contract.work.WorkSteps.MAX_STEPS + 1, was.maxWallClockSeconds(), was.maxCostMillicents(), was.maxCallsPerItem(), was.protectedPaths());

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> policies.createVersion(new WorkPolicy.Profile(
                profile, before.name(), 2, before.precedence(), before.modes(), over)));

        assertTrue(refused.getMessage().contains("50"), refused.getMessage());
        assertEquals(before, current());
    }

    @Test void stalePolicyCannotReplaceTheMapping() {
        assertThrows(IllegalArgumentException.class, () -> policies.save(repository,
                new WorkPolicyRegistry.Input(0, pin(), Map.of("TEST-replacement", pin()))));
        assertTrue(policies.get(repository).mappings().containsKey(LABEL));
        assertEquals(1, policies.get(repository).revision());
    }

    @Test void blankLabelsCannotBeSaved() {
        assertThrows(IllegalArgumentException.class, () -> policies.save(repository,
                new WorkPolicyRegistry.Input(1, pin(), Map.of(" ", pin()))));
        assertTrue(policies.get(repository).mappings().containsKey(LABEL));
    }

    @Test void aDeletedProfileCannotAcquireANewVersion() throws Exception {
        WorkPolicy.Profile before = current();
        execute("UPDATE autonomy_profile SET deleted=true WHERE id=?", profile);
        assertThrows(IllegalArgumentException.class, () -> policies.createVersion(new WorkPolicy.Profile(
                profile, before.name(), 2, before.precedence(), before.modes())));
    }

    @Test void aNewVersionLeavesTheExistingMappingPinned() {
        WorkPolicy.Profile before = current();
        policies.createVersion(new WorkPolicy.Profile(profile, before.name(), 2, before.precedence(), Map.of()));
        assertEquals(before, current());
        assertEquals(1, policies.get(repository).mappings().get(LABEL).version());
    }
    @Test void firstSaveCreatesARevisionEvenWithoutMappings() {
        UUID id = repositories.create(new RepositoryInput("github", forge.baseUrl(), "TEST-work",
                "TEST-" + UUID.randomUUID(), true, null, account)).id();
        extraRepositories.add(id);
        assertEquals(0, policies.get(id).revision());
        Policy created = policies.save(id, new Input(0, pin(), Map.of()));
        assertEquals(new Policy(1, current(), Map.of()), created);
        assertEquals(created, policies.save(id, new Input(1, pin(), Map.of())));
        assertEquals(created, policies.get(id));
    }

    @Test void identicalAndReorderedMappingsKeepTheRevision() {
        Pin other = otherPin();
        Map<String, Pin> labels = new LinkedHashMap<>();
        labels.put(LABEL, pin());
        labels.put("TEST-extra", other);
        Policy added = save(1, pin(), labels);
        assertEquals(2, added.revision());
        assertEquals(added, save(2, pin(), labels));
        Map<String, Pin> reversed = new LinkedHashMap<>();
        reversed.put("TEST-extra", other);
        reversed.put(LABEL, pin());
        assertEquals(added, save(2, pin(), reversed));
        assertEquals(added, policies.get(repository));
        Policy removed = save(2, pin(), Map.of(LABEL, pin()));
        assertEquals(3, removed.revision());
        assertEquals(Map.of(LABEL, current()), removed.mappings());
    }

    @Test void movingTheSamePinToAnotherLabelChangesThePolicy() {
        Policy moved = save(1, pin(), Map.of("TEST-renamed", pin()));
        assertEquals(2, moved.revision());
        assertEquals(Map.of("TEST-renamed", current()), moved.mappings());
    }

    @Test void staleIdenticalSaveStillRequiresReload() {
        IllegalArgumentException stale = assertThrows(IllegalArgumentException.class,
                () -> save(0, pin(), Map.of(LABEL, pin())));
        assertEquals("Policy changed; reload it", stale.getMessage());
        assertEquals(1, policies.get(repository).revision());
    }

    @Test void missingVersionsInEitherFieldLeaveThePolicyIntact() {
        Policy before = policies.get(repository);
        Pin missing = new Pin(profile, 2);
        assertThrows(IllegalArgumentException.class, () -> save(1, missing, Map.of(LABEL, pin())));
        assertThrows(IllegalArgumentException.class, () -> save(1, pin(), Map.of(LABEL, pin(), "TEST-extra", missing)));
        assertEquals(before, policies.get(repository));
    }

    @Test void ceilingIdentityAndVersionEachAdvanceOnce() {
        Pin other = otherPin();
        Policy changed = save(1, other, Map.of(LABEL, pin()));
        assertEquals(2, changed.revision());
        assertEquals(other.id(), changed.ceiling().id());
        Policy upgraded = save(2, nextVersion(changed.ceiling()), Map.of(LABEL, pin()));
        assertEquals(3, upgraded.revision());
        assertEquals(2, upgraded.ceiling().version());
    }

    @Test void mappingIdentityAndVersionEachAdvanceOnce() {
        Pin other = otherPin();
        Policy changed = save(1, pin(), Map.of(LABEL, other));
        assertEquals(2, changed.revision());
        assertEquals(other.id(), changed.mappings().get(LABEL).id());
        Pin next = nextVersion(changed.mappings().get(LABEL));
        Policy upgraded = save(2, pin(), Map.of(LABEL, next));
        assertEquals(3, upgraded.revision());
        assertEquals(2, upgraded.mappings().get(LABEL).version());
    }

    @Test void changingCeilingAndMappingsTogetherAdvancesOnlyOnce() {
        Pin next = nextVersion(current());
        Policy changed = save(1, next, Map.of("TEST-replacement", next));
        assertEquals(2, changed.revision());
        assertEquals(2, changed.ceiling().version());
        assertEquals(Map.of("TEST-replacement", changed.ceiling()), changed.mappings());
    }

    private Policy save(long revision, Pin ceiling, Map<String, Pin> mappings) {
        return policies.save(repository, new Input(revision, ceiling, mappings));
    }

    private Pin otherPin() {
        UUID id = UUID.randomUUID();
        extraProfiles.add(id);
        policies.createVersion(new WorkPolicy.Profile(id, "TEST-profile-" + id, 1, 1_000_000_101, current().modes()));
        return new Pin(id, 1);
    }

    private Pin nextVersion(WorkPolicy.Profile first) {
        policies.createVersion(new WorkPolicy.Profile(first.id(), first.name(), 2, first.precedence(), first.modes()));
        return new Pin(first.id(), 2);
    }
}
