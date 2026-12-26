package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;

import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import io.restassured.response.ValidatableResponse;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Raise limits as the dashboard calls it (artyomsv/code-spire#755). The user is the test's own {@code @TestSecurity}. */
final class LimitRaiseCalls {
    static final String NOTE = "TEST-raise note";

    private LimitRaiseCalls() {}

    /**
     * What the admin asks for.
     *
     * @param numbers what the admin saw and confirmed
     */
    record Raise(boolean adoptLimits, long extraRuns, long extraRepairs, WorkLimitRaise.Numbers numbers) {
        static Raise moreBuilds(long builds, WorkLimitRaise.Numbers numbers) {
            return new Raise(false, builds, 0, numbers);
        }

        static Raise moreRepairs(long repairs, WorkLimitRaise.Numbers numbers) {
            return new Raise(false, 0, repairs, numbers);
        }

        static Raise adoptedLimits(WorkLimitRaise.Numbers numbers) {
            return new Raise(true, 0, 0, numbers);
        }
    }

    static ValidatableResponse post(String id, long revision, Raise raise) {
        Map<String, Object> body = new HashMap<>();
        body.put("expectedRevision", revision);
        body.put("adoptLimits", raise.adoptLimits());
        body.put("extraRuns", raise.extraRuns());
        body.put("extraRepairs", raise.extraRepairs());
        body.put("note", NOTE);
        body.put("newLimits", raise.numbers());
        return given().contentType("application/json").body(body).post(path(id)).then();
    }

    static ValidatableResponse preview(String id) {
        return given().get(path(id)).then();
    }

    /** A label of a repository. The ceiling and the other labels stay when the profile behind it is changed. */
    record MappedLabel(WorkPolicyRegistry policies, UUID repository, String label) {
        /** Saves the next version of the profile with these limits, and maps the label to it. */
        WorkPolicy.Profile limitedTo(WorkPolicyLimits limits) {
            return changed(limits, mapped().modes());
        }

        /** As {@link #limitedTo}, with one mode of the profile changed too. */
        WorkPolicy.Profile limitedTo(WorkPolicyLimits limits, Map.Entry<WorkPolicy.Phase, String> mode) {
            Map<WorkPolicy.Phase, String> modes = new EnumMap<>(mapped().modes());
            modes.put(mode.getKey(), mode.getValue());
            return changed(limits, modes);
        }

        private WorkPolicy.Profile mapped() {
            return policies.get(repository).mappings().get(label);
        }

        private WorkPolicy.Profile changed(WorkPolicyLimits limits, Map<WorkPolicy.Phase, String> modes) {
            WorkPolicy.Profile mapped = mapped();
            WorkPolicyRegistry.Policy policy = policies.get(repository);
            WorkPolicy.Profile next = policies.createVersion(new WorkPolicy.Profile(mapped.id(), mapped.name(), mapped.version() + 1,
                    mapped.precedence(), modes, limits));
            Map<String, WorkPolicyRegistry.Pin> mapping = pins(policy);
            mapping.put(label, new WorkPolicyRegistry.Pin(next.id(), next.version()));
            policies.save(repository, new WorkPolicyRegistry.Input(policy.revision(),
                    new WorkPolicyRegistry.Pin(policy.ceiling().id(), policy.ceiling().version()), mapping));
            return next;
        }
    }

    /** Makes a new profile with the modes of the ceiling and these limits the ceiling. The caller removes it by its id. */
    static WorkPolicy.Profile newCeiling(WorkPolicyRegistry policies, UUID repository, WorkPolicyLimits limits) {
        WorkPolicyRegistry.Policy policy = policies.get(repository);
        UUID id = UUID.randomUUID();
        WorkPolicy.Profile next = policies.createVersion(new WorkPolicy.Profile(id, "TEST-ceiling-" + id, 1,
                2_000_000_000 + Math.abs(id.hashCode() % 100_000_000), policy.ceiling().modes(), limits));
        policies.save(repository, new WorkPolicyRegistry.Input(policy.revision(), new WorkPolicyRegistry.Pin(id, 1), pins(policy)));
        return next;
    }

    private static Map<String, WorkPolicyRegistry.Pin> pins(WorkPolicyRegistry.Policy policy) {
        Map<String, WorkPolicyRegistry.Pin> mapping = new HashMap<>();
        policy.mappings().forEach((name, profile) -> mapping.put(name, new WorkPolicyRegistry.Pin(profile.id(), profile.version())));
        return mapping;
    }

    private static String path(String id) {
        return "/api/work-items/" + id + "/limit-raise";
    }
}
