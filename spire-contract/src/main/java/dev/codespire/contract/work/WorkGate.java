package dev.codespire.contract.work;

import dev.codespire.contract.event.RunResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Complete gate fact in the encrypted aggregate stream; its SQL row is a synchronous projection. */
public record WorkGate(UUID id, long version, String state, String phase, long generation, long itemRevision,
                       long policyRevision, WorkItemEvent.Authority authority, String artifact,
                       Instant openedAt, Instant expiresAt, String resolver, String channel, String answerKey, String note,
                       Refusal refusal) {
    /** Only protected-path decisions have a refusal and no expiry. Step numbers here are one-based. */
    public record Refusal(UUID attemptId, String runId, int step, List<RunResult.BlockedChange> blocked) {
        public Refusal {
            blocked = List.copyOf(blocked);
            if (blocked.isEmpty()) throw new IllegalArgumentException("A refusal names the blocked changes");
        }
    }

    public WorkGate(UUID id, long version, String state, String phase, long generation, long itemRevision,
                    long policyRevision, WorkItemEvent.Authority authority, String artifact,
                    Instant openedAt, Instant expiresAt, String resolver, String channel, String answerKey, String note) {
        this(id, version, state, phase, generation, itemRevision, policyRevision, authority, artifact,
                openedAt, expiresAt, resolver, channel, answerKey, note, null);
    }

    public WorkGate resolve(String outcome,String subject,String key,String decisionNote) {
        return resolve(outcome,subject,subject==null?"system":"dashboard",key,decisionNote);
    }
    public WorkGate resolve(String outcome,String subject,String answerChannel,String key,String decisionNote) {
        return new WorkGate(id,version+1,outcome,phase,generation,itemRevision,policyRevision,authority,artifact,
                openedAt,expiresAt,subject,answerChannel,key,decisionNote,refusal);
    }

    public static String artifactOf(WorkItemEvent item) {
        if ("land".equals(item.phase()))
            return item.progress().execution()==null?null:item.progress().execution().head();
        // A reused plan awaiting fresh approval also binds the new base and execution settings.
        if ("plan".equals(item.phase()) && item.preparation()!=null && item.draft()!=null && !item.draft().planApproved())
            return item.preparation().binding();
        // A generated item's spec or plan gate asks about the written artifact (M4 slice 3, A6).
        if(item.draft()!=null && java.util.Set.of("spec","plan").contains(item.phase())) {
            WorkPreparation.Artifact written=item.draft().artifactFor(item.phase());
            return written==null?null:written.sha256();
        }
        return item.preparation()==null?null:item.preparation().binding();
    }
}
