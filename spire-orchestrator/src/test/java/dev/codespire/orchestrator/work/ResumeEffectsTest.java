package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.work.ResumeEffects.Aspect;
import dev.codespire.orchestrator.work.ResumeEffects.Effect;
import dev.codespire.orchestrator.work.ResumeEffects.Kind;
import dev.codespire.orchestrator.work.ResumeEffects.PullRequest;
import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResumeEffectsTest {
    private static Effect of(List<Effect> effects, Aspect aspect) {
        assertEquals(Arrays.asList(Aspect.values()), effects.stream().map(Effect::aspect).toList());
        return effects.get(aspect.ordinal());
    }

    @Test
    void continueRemovesNothing() {
        for (List<Effect> effects : List.of(ResumeEffects.continued(true, "TEST-next"),
                ResumeEffects.continued(false, "TEST-next"), ResumeEffects.fixed("review"))) {
            assertEquals(Kind.NEXT, of(effects, Aspect.NEXT).kind());
            assertTrue(effects.stream().noneMatch(effect -> effect.kind() == Kind.REMOVE));
        }
        assertTrue(of(ResumeEffects.continued(false, "TEST-next"), Aspect.PULL_REQUEST).text().contains("None yet"));
        assertTrue(of(ResumeEffects.fixed("land"), Aspect.NEXT).text().startsWith("The land fix"));
    }

    @Test
    void onlyStartOverDiscardsThePlan() {
        assertEquals(Kind.KEEP, of(ResumeEffects.restarted(Choice.BACK_TO_PLAN, PullRequest.OPEN), Aspect.PLAN).kind());
        assertEquals(Kind.REMOVE, of(ResumeEffects.restarted(Choice.START_OVER, PullRequest.OPEN), Aspect.PLAN).kind());
    }

    @Test
    void aRestartClosesOnlyAnOpenPullRequest() {
        for (Choice choice : List.of(Choice.BACK_TO_PLAN, Choice.START_OVER)) {
            assertEquals(Kind.REMOVE, of(ResumeEffects.restarted(choice, PullRequest.OPEN), Aspect.PULL_REQUEST).kind());
            assertEquals("None to close", of(ResumeEffects.restarted(choice, PullRequest.NONE), Aspect.PULL_REQUEST).text());
            assertTrue(of(ResumeEffects.restarted(choice, PullRequest.CLOSED), Aspect.PULL_REQUEST).text().startsWith("Already closed"));
        }
    }

    @Test
    void landAlwaysNeedsANewDecision() {
        for (boolean needsReview : List.of(true, false)) {
            String next = ResumeEffects.next("land", false, needsReview);
            assertTrue(next.contains("new land decision") && next.contains("does not merge"), next);
            assertEquals(needsReview, next.startsWith("A new review first"));
        }
        assertTrue(ResumeEffects.next("review", true, false).startsWith("You decide"));
        assertEquals("A new review of the current head", ResumeEffects.next("review", false, false));
    }
}
