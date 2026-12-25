package dev.codespire.contract.work;

import dev.codespire.worksource.CurrentLabel;
import dev.codespire.worksource.LabelEvent;
import java.util.*;

/** Versioned operator policy. Names have no executable meaning. Missing phases grant nothing. */
public final class WorkPolicy {
    private WorkPolicy() {}
    public enum Phase { INTAKE, SPEC, PLAN, BUILD, VERIFY, REVIEW, DELIVER, LAND }
    public record Profile(UUID id, String name, long version, int precedence, Map<Phase, String> modes, WorkPolicyLimits limits) {
        public Profile(UUID id, String name, long version, int precedence, Map<Phase, String> modes) {
            this(id, name, version, precedence, modes, WorkPolicyLimits.inactive());
        }
        public Profile {
            Objects.requireNonNull(id);
            if (name == null || name.isBlank() || version < 1 || precedence < 0)
                throw new IllegalArgumentException("Profile name, version and nonnegative precedence are required");
            EnumMap<Phase, String> complete = new EnumMap<>(Phase.class);
            for (Phase phase : Phase.values()) {
                String mode = modes == null ? "off" : modes.getOrDefault(phase, "off");
                if (mode == null || !vocabulary(phase).contains(mode)) throw new IllegalArgumentException("Invalid mode for " + phase);
                complete.put(phase, mode);
            }
            modes = Map.copyOf(complete);
            limits = limits == null ? WorkPolicyLimits.inactive() : limits;
        }
    }
    public record IgnoredLabel(String label, String reason, String actorId, LabelEvent.Origin origin) {}
    public record AppliedLabel(String label, String actorId, LabelEvent.Origin origin, String eventId, UUID profileId, long profileVersion) {}
    /** @param extraRuns the granted runs that are inside {@code limits} (artyomsv/code-spire#755); 0 on every event written before them */
    public record Selection(Profile selected, Map<Phase, String> effective, List<IgnoredLabel> ignored, String reason, List<AppliedLabel> applied, Profile ceiling, WorkPolicyLimits limits, long extraRuns) {
        public Selection(Profile selected, Map<Phase, String> effective, List<IgnoredLabel> ignored, String reason, List<AppliedLabel> applied, Profile ceiling, WorkPolicyLimits limits) {
            this(selected, effective, ignored, reason, applied, ceiling, limits, 0);
        }
        public Selection(Profile selected, Map<Phase, String> effective, List<IgnoredLabel> ignored, String reason, List<AppliedLabel> applied, Profile ceiling) {
            this(selected, effective, ignored, reason, applied, ceiling, WorkPolicyLimits.inactive());
        }
        public Selection { effective = Map.copyOf(effective); ignored = List.copyOf(ignored); applied = List.copyOf(applied); limits = limits == null ? WorkPolicyLimits.inactive() : limits; }

        /** The limits without the grant: what the profiles, the ceiling and the admission allow. */
        public WorkPolicyLimits baseLimits() { return limits.withRuns(limits.maxRunsPerItem() - extraRuns); }

        /** The same selection with {@code total} granted runs on top of its base. A base of 0 runs stops the item whatever was granted. */
        public Selection withExtraRuns(long total) {
            WorkPolicyLimits base = baseLimits();
            // Only what fits counts as granted, so baseLimits() stays exact when the sum reaches the largest number.
            long granted = base.maxRunsPerItem() == 0 ? 0 : Math.min(total, Long.MAX_VALUE - base.maxRunsPerItem());
            return new Selection(selected, effective, ignored, reason, applied, ceiling,
                    base.withRuns(base.maxRunsPerItem() + granted), granted);
        }
    }

    /** What the operators configured for the item's repository, as it is read now. */
    public record Rules(Set<String> allowedActors, Map<String, Profile> mappings, Profile ceiling) {}

    /**
     * What the item's admission still binds. Null modes and null limits bind nothing.
     *
     * @param extraRuns added after the meet, so a grant may exceed every bound and is never a clamp by itself
     */
    public record Admission(Map<Phase, String> modes, WorkPolicyLimits limits, long extraRuns) {
        public static final Admission NONE = new Admission(null, null, 0);

        public Admission {
            modes = modes == null ? null : Map.copyOf(modes);
        }
    }

    public static Selection select(List<CurrentLabel> current, Set<String> allowedActors,
                                   Map<String, Profile> mappings, Profile ceiling, Map<Phase, String> admitted) {
        return select(current, allowedActors, mappings, ceiling, admitted, null);
    }

    public static Selection select(List<CurrentLabel> current, Set<String> allowedActors,
                                   Map<String, Profile> mappings, Profile ceiling, Map<Phase, String> admitted,
                                   WorkPolicyLimits admittedLimits) {
        return select(current, new Rules(allowedActors, mappings, ceiling), new Admission(admitted, admittedLimits, 0));
    }

    public static Selection select(List<CurrentLabel> current, Rules rules, Admission admission) {
        Labels labels = Labels.of(current, rules);
        Profile ceiling = rules.ceiling();
        if (labels.eligible().isEmpty())
            return new Selection(null, Map.of(), labels.ignored(), "no_eligible_label", labels.applied(), ceiling);
        if (ceiling == null) return new Selection(null, Map.of(), labels.ignored(), "ceiling_missing", labels.applied(), null);
        Profile selected = labels.eligible().stream().min(Comparator.comparingInt(Profile::precedence)).orElseThrow();
        List<Profile> bounds = new ArrayList<>(labels.eligible());
        bounds.add(ceiling);
        Map<Phase, String> effective = effectiveModes(bounds, admission.modes());
        List<WorkPolicyLimits> limits = new ArrayList<>(bounds.stream().map(Profile::limits).toList());
        if (admission.limits() != null) limits.add(admission.limits());
        WorkPolicyLimits effectiveLimits = WorkPolicyLimits.meet(limits, Set.of());
        boolean clamped = selected.precedence() > ceiling.precedence() || !effective.equals(selected.modes()) || !effectiveLimits.equals(selected.limits());
        return new Selection(selected, effective, labels.ignored(), clamped ? "policy_clamped" : "policy_selected", labels.applied(), ceiling, effectiveLimits)
                .withExtraRuns(admission.extraRuns());
    }

    /** The mapped labels of an item: the profiles they select, and why a label selects none. */
    private record Labels(List<Profile> eligible, List<AppliedLabel> applied, List<IgnoredLabel> ignored) {
        static Labels of(List<CurrentLabel> current, Rules rules) {
            Labels labels = new Labels(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            for (CurrentLabel label : current) {
                Profile profile = rules.mappings().get(label.label());
                if (profile == null) continue;
                String reason = refusal(label, rules.allowedActors());
                if (reason != null) labels.ignored.add(new IgnoredLabel(label.label(), reason, label.trackerActorId(), label.origin()));
                else {
                    labels.eligible.add(profile);
                    labels.applied.add(new AppliedLabel(label.label(), label.trackerActorId(), label.origin(), label.eventId(), profile.id(), profile.version()));
                }
            }
            return labels;
        }

        private static String refusal(CurrentLabel label, Set<String> allowedActors) {
            if (label.trackerActorId() == null || label.trackerActorId().isBlank()) return "actor_id_missing";
            if (label.origin() == null || label.origin() == LabelEvent.Origin.UNATTRIBUTED) return "label_unattributed";
            return allowedActors.contains(label.trackerActorId()) ? null : "actor_not_allowed";
        }
    }

    private static Map<Phase, String> effectiveModes(List<Profile> bounds, Map<Phase, String> admitted) {
        EnumMap<Phase, String> effective = new EnumMap<>(Phase.class);
        for (Phase phase : Phase.values()) {
            List<String> vocabulary = vocabulary(phase);
            int rank = bounds.stream().mapToInt(profile -> vocabulary.indexOf(profile.modes().get(phase))).min().orElse(0);
            if (admitted != null) rank = Math.min(rank, vocabulary.indexOf(admitted.getOrDefault(phase, "off")));
            effective.put(phase, vocabulary.get(rank));
        }
        return effective;
    }

    private static List<String> vocabulary(Phase phase) {
        return switch (phase) {
            case DELIVER -> List.of("off", "draft_pr", "pr");
            case LAND -> List.of("off", "approve", "auto_if_green");
            default -> List.of("off", "approve", "auto");
        };
    }
}
