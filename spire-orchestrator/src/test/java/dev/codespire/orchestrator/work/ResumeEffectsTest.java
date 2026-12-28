package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.work.ResumeEffects.Aspect;
import dev.codespire.orchestrator.work.ResumeEffects.Effect;
import dev.codespire.orchestrator.work.ResumeEffects.Kind;
import dev.codespire.orchestrator.work.ResumeEffects.PullRequest;
import dev.codespire.orchestrator.work.ResumeEffects.Start;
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
    void continueRemovesNothingAndKeepsCheckpoints() {
        for (PullRequest state : PullRequest.values()) {
            List<Effect> effects = ResumeEffects.continued(state, Start.REVIEW);
            assertTrue(effects.stream().noneMatch(effect -> effect.kind() == Kind.REMOVE));
            assertTrue(of(effects, Aspect.STEPS).text().contains("checkpoints are kept"));
        }
    }

    @Test
    void continueSaysThatThePullRequestIsOpenOnlyWhenItIs() {
        for (PullRequest state : PullRequest.values())
            assertEquals(state == PullRequest.OPEN,
                    of(ResumeEffects.continued(state, Start.REVIEW), Aspect.PULL_REQUEST).text().contains("Stays open"));
        assertEquals("Already closed", of(ResumeEffects.fixed("review", PullRequest.CLOSED), Aspect.PULL_REQUEST).text());
    }

    @Test
    void aFixNamesItsKindAndItsOriginalTargets() {
        String next = of(ResumeEffects.fixed("land", PullRequest.OPEN), Aspect.NEXT).text();
        assertTrue(next.startsWith("The land fix") && next.contains("original targets"), next);
    }

    @Test
    void onlyStartOverDiscardsThePlanAndBothRestartsOpenANewPullRequest() {
        List<Effect> back = ResumeEffects.restarted(Choice.BACK_TO_PLAN, PullRequest.OPEN);
        List<Effect> over = ResumeEffects.restarted(Choice.START_OVER, PullRequest.OPEN);
        assertEquals(Kind.KEEP, of(back, Aspect.PLAN).kind());
        assertEquals(Kind.REMOVE, of(over, Aspect.PLAN).kind());
        for (List<Effect> effects : List.of(back, over))
            assertTrue(of(effects, Aspect.NEXT).text().contains("opens a new pull request"));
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
        for (Start start : List.of(Start.REVIEW_THEN_LAND, Start.LAND_DECISION)) {
            String next = of(ResumeEffects.continued(PullRequest.OPEN, start), Aspect.NEXT).text();
            assertTrue(next.contains("new land decision") && next.contains("does not merge"), next);
        }
    }
}
