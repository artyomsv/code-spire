package dev.codespire.worksource;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class WorkSourceActivityTest {
    final UUID gate=UUID.randomUUID();
    final String head="a".repeat(64);
    @Test void exactCommandBindsGenerationArtifactAndDecision() {
        var result=WorkSourceActivity.comment("TEST-comment","900123","/approve "+gate+" 7 "+head).answer();
        assertEquals(gate,result.gateId());assertEquals(7,result.generation());assertEquals(head,result.artifact());assertTrue(result.approve());
    }
    @Test void rejectionUsesTheSameBinding() {
        var result=WorkSourceActivity.comment("TEST-comment","900123","/reject "+gate+" 7 "+head).answer();assertFalse(result.approve());
    }
    @Test void ordinaryWordsAreNotCommands() {
        assertNull(WorkSourceActivity.comment("TEST-comment","900123","approve "+gate+" 7 "+head).answer());
    }
    @Test void missingArtifactIsAnExplicitDash() {
        assertNull(WorkSourceActivity.comment("TEST-comment","900123","/approve "+gate+" 7").answer());
        assertNull(WorkSourceActivity.comment("TEST-comment","900123","/approve "+gate+" 7 -").answer().artifact());
    }
    @Test void embeddedCommandDoesNotGrantAnAnswer() {
        assertNull(WorkSourceActivity.comment("TEST-comment","900123","TEST quoting /approve "+gate+" 7 "+head).answer());
    }
    @Test void malformedGenerationIsACommandWithNoAnswer() {
        var activity=WorkSourceActivity.comment("TEST-comment","900123","/approve "+gate+" 99999999999999999999999 "+head);
        assertNull(activity.answer());
        assertEquals(new WorkSourceActivity.Command("approve",false),activity.command());
    }
    @Test void onlyTheLowerCaseWordAloneIsBare() {
        assertEquals(new WorkSourceActivity.Command("approve",true),WorkSourceActivity.comment("TEST-comment","900123","  /approve\n").command());
        assertEquals(new WorkSourceActivity.Command("reject",false),WorkSourceActivity.comment("TEST-comment","900123","/Reject").command());
        assertEquals(new WorkSourceActivity.Command("approve",false),WorkSourceActivity.comment("TEST-comment","900123","/approve\nthanks").command());
    }
    @Test void aCommandMustBeTheFirstWord() {
        for(String text:new String[]{"approve","TEST /approve","> /approve","/approved","/approve-this","/path/fix",""})
            assertNull(WorkSourceActivity.comment("TEST-comment","900123",text).command(),text);
        assertNull(WorkSourceActivity.comment("TEST-comment","900123",null).command());
    }
    @Test void readersAreLimitedUntilAnAdapterSaysOtherwise() {
        var time=java.time.Instant.parse("1970-01-01T00:00:00Z");
        var activity=WorkSourceActivity.comment("TEST-comment","900123","/fix").at(time);
        assertFalse(activity.unrestricted());
        var open=activity.withoutRestriction();
        assertTrue(open.unrestricted());assertEquals(activity.command(),open.command());assertEquals(time,open.occurredAt());
        assertTrue(open.at(time).unrestricted());
    }
    @Test void theTimeKeepsTheCommand() {
        var time=java.time.Instant.parse("1970-01-01T00:00:00Z");
        var activity=WorkSourceActivity.comment("TEST-comment","900123","/fix").at(time);
        assertEquals(new WorkSourceActivity.Command("fix",true),activity.command());assertEquals(time,activity.occurredAt());
    }
}
