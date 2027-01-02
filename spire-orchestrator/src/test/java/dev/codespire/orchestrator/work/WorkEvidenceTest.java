package dev.codespire.orchestrator.work;

import dev.codespire.worksource.*;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkEvidenceTest {
    final WorkIssueRef ref=new WorkIssueRef(WorkSourceType.GITHUB,"https://api.github.com","10001","50001");
    final WorkIssueLocation issue=new WorkIssueLocation(ref,"42",URI.create("https://github.com/TEST-work/TEST-repo/issues/42"));
    LabelEvent event(int number){return new LabelEvent("TEST-event-"+number,ref,"TEST-label",LabelEvent.Action.ADD,"900123",Instant.ofEpochSecond(number),null,LabelEvent.Origin.AUDIT_TRAIL);}
    WorkTicket ticket(WorkIssueLocation location,Set<String> labels){return new WorkTicket(location,"TEST-title","TEST-body","open",labels);}
    class Source implements WorkSource {
        int reads,pages;
        java.util.function.IntFunction<Fetch> fetch=n->new Fetch.Found(ticket(issue,Set.of("TEST-label")));
        java.util.function.IntFunction<WorkPage<LabelEvent>> audit=n->new WorkPage<>(List.of(event(1)),null);
        public Set<Capability> capabilities(){return Set.of(Capability.LABEL_AUDIT);}
        public WorkPage<WorkIssueLocation> candidates(String cursor){throw new UnsupportedOperationException();}
        public Fetch fetch(WorkIssueLocation ignored){return fetch.apply(++reads);}
        public WorkPage<LabelEvent> labelEvents(WorkIssueLocation ignored,String cursor){return audit.apply(++pages);}
        public String comment(WorkIssueLocation ignored,String text,String effect){throw new UnsupportedOperationException();}
        public void transition(WorkIssueLocation ignored,String transition,String effect){throw new UnsupportedOperationException();}
    }
    @Test
    void changingTicketTextCannotBindAResumeEvenWhenLabelsAgree() {
        Source source = new Source();
        source.fetch = n -> new WorkSource.Fetch.Found(
                new WorkTicket(issue, "TEST-title", "TEST-body-" + n, "open", Set.of("TEST-label")));
        WorkEvidence evidence = WorkEvidence.read(source, issue, null);
        assertNull(evidence.failure());
        assertNull(evidence.ticketDigest());
        assertNotNull(WorkEvidence.read(new Source(), issue, null).ticketDigest());
    }

    @Test void intakeRejectsConflictingReadsAndNeverAuditsAClosedTicket() {
        Source source = new Source();
        source.fetch = n -> new WorkSource.Fetch.Found(new WorkTicket(issue, "TEST-title", "TEST-body", "TEST-status",
                Set.of("TEST-label"), null, null, n == 1 ? WorkTicket.State.OPEN : WorkTicket.State.CLOSED));
        var changed = assertInstanceOf(WorkEvidence.class, WorkEvidence.intake(() -> source, issue, null));
        assertEquals("tracker_changed_during_read", changed.failure());
        assertEquals(3, changed.reading().requests());
        var closed = assertInstanceOf(WorkObservation.Closed.class, WorkEvidence.intake(() -> source, issue, event(1)));
        assertEquals(1, closed.reading().requests());
        assertEquals(1, source.pages);
        assertEquals(3, source.reads);
    }

    @Test void anUnwatchedRefusalHasNoListConfirmation() {
        Source source = new Source();
        source.fetch = n -> new WorkSource.Fetch.Unavailable("TEST-missing", WorkSource.Fetch.Refusal.GONE, null);
        var reading = WorkEvidence.intake(() -> source, issue, null).reading();
        assertEquals(WorkSource.Fetch.Refusal.GONE, reading.access().ticket());
        assertEquals(WorkTitleAccess.Check.NONE, reading.access().check());
        assertEquals(1, reading.requests());
    }

    @Test void aTimeoutCannotSupplyEvidence() {
        Source source = new Source();
        source.fetch = n -> { throw new java.util.concurrent.CompletionException(new java.net.http.HttpTimeoutException("TEST")); };
        var failure = assertInstanceOf(WorkEvidence.class, WorkEvidence.intake(() -> source, issue, null));
        assertEquals("tracker_unavailable", failure.failure());
        assertEquals(1, failure.reading().requests());
    }

    @Test void onlyMatchingReadsCanConfirmOpenAcrossTheAudit() {
        Source source = new Source();
        source.fetch = n -> new WorkSource.Fetch.Found(new WorkTicket(issue, "TEST-title", "TEST-body", "TEST-status",
                Set.of("TEST-label"), null, null, n == 1 ? WorkTicket.State.CLOSED : WorkTicket.State.OPEN));
        WorkEvidence changed = WorkEvidence.read(source, issue, null);
        assertEquals(WorkTicket.State.UNKNOWN, changed.state());
        assertNull(changed.ticketDigest());
        WorkEvidence stable = WorkEvidence.read(source, issue, null).orUnanswered();
        assertEquals(WorkTicket.State.OPEN, stable.state());
        assertEquals(stable.state(), stable.resumeFacts().state());
        source.audit = n -> { throw new WorkSourceException("TEST-audit"); };
        WorkEvidence failed = WorkEvidence.read(source, issue, null).orUnanswered();
        assertEquals("tracker_unavailable", failed.failure());
        assertEquals(WorkTicket.State.UNKNOWN, failed.state());
    }

    @Test void repeatedReadsBindTheSameTicketDespiteDifferentReadTimes() {
        Source source = new Source();
        source.fetch = n -> new WorkSource.Fetch.Found(ticket(issue, Set.of("TEST-label")).startedAt(Instant.ofEpochSecond(n)));
        WorkEvidence first = WorkEvidence.read(source, issue, null);
        WorkEvidence second = WorkEvidence.read(source, issue, null);
        assertNotNull(first.ticketDigest());
        assertNotEquals(first.title().readStartedAt(), second.title().readStartedAt());
        assertEquals(first.resumeFacts(), second.resumeFacts());
    }

    @Test void completeEvidenceCanAttribute(){Source source=new Source();WorkEvidence evidence=WorkEvidence.read(source,issue,null);assertNull(evidence.failure());assertEquals(LabelEvent.Origin.AUDIT_TRAIL,evidence.labels().getFirst().origin());assertEquals(2,source.reads);}
    /** The ticket was renamed while its label history was read. */
    @Test void theTitleIsTheOneOfTheSecondRead() {
        Source source=new Source();
        source.fetch=n->new WorkSource.Fetch.Found(new WorkTicket(issue,"TEST-title "+n,"TEST-body","open",Set.of("TEST-label"),Instant.ofEpochSecond(n)));
        assertEquals(new TicketTitle("TEST-title 2",Instant.ofEpochSecond(2)),WorkEvidence.read(source,issue,null).title());
    }
    /** All of them, also one that nobody is known to have added; a ticket that was not read has none to keep. */
    @Test void theItemKeepsTheTitleWithEveryLabelName() {
        Source source=new Source();
        source.fetch=n->new WorkSource.Fetch.Found(ticket(issue,Set.of("TEST-label","TEST-unattributed")));
        assertEquals(new TicketTitle("TEST-title",null,Set.of("TEST-label","TEST-unattributed")),WorkEvidence.read(source,issue,null).observed());
        source.fetch=n->new WorkSource.Fetch.Unavailable("TEST-outage");
        assertNull(WorkEvidence.read(source,issue,null).observed());
    }
    @Test void missingFirstReadIsUnavailable(){Source source=new Source();source.fetch=n->new WorkSource.Fetch.Unavailable("TEST-outage");assertEquals("tracker_unavailable",WorkEvidence.read(source,issue,null).failure());}
    @Test void firstReadMustNameTheRequestedIdentity(){Source source=new Source();source.fetch=n->new WorkSource.Fetch.Found(ticket(otherIssue(),Set.of("TEST-label")));assertEquals("issue_identity_changed",WorkEvidence.read(source,issue,null).failure());}
    @Test void missingSecondReadIsUnavailable(){Source source=new Source();source.fetch=n->n==1?new WorkSource.Fetch.Found(ticket(issue,Set.of("TEST-label"))):new WorkSource.Fetch.Unavailable("TEST-outage");assertEquals("tracker_unavailable",WorkEvidence.read(source,issue,null).failure());}
    @Test void secondReadMustStillNameTheSameIdentity(){Source source=new Source();source.fetch=n->new WorkSource.Fetch.Found(ticket(n==1?issue:otherIssue(),Set.of("TEST-label")));assertEquals("tracker_changed_during_read",WorkEvidence.read(source,issue,null).failure());}
    @Test void changedLabelsRequireAnotherObservation(){Source source=new Source();source.fetch=n->new WorkSource.Fetch.Found(ticket(issue,n==1?Set.of("TEST-label"):Set.of()));assertEquals("tracker_changed_during_read",WorkEvidence.read(source,issue,null).failure());}
    @Test void anAuditOutageKeepsOnlyAnUnattributedAllowedHint(){Source source=new Source();source.audit=n->{throw new WorkSourceException("TEST-outage");};WorkEvidence evidence=WorkEvidence.read(source,issue,event(1));assertNull(evidence.failure());assertEquals(LabelEvent.Origin.UNATTRIBUTED,evidence.labels().getFirst().origin());assertEquals("900123",evidence.labels().getFirst().trackerActorId());}
    @Test void aTwentyFirstPageCannotProveAttribution(){Source source=new Source();source.audit=n->new WorkPage<>(List.of(event(n)),n==21?null:Integer.toString(n+1));WorkEvidence evidence=WorkEvidence.read(source,issue,null);assertEquals(LabelEvent.Origin.UNATTRIBUTED,evidence.labels().getFirst().origin());assertEquals(20,source.pages);}
    @Test void oversizedHistoryCannotProveAttribution(){Source source=new Source();source.audit=n->new WorkPage<>(java.util.stream.IntStream.rangeClosed(1,2001).mapToObj(this::event).toList(),null);assertEquals(LabelEvent.Origin.UNATTRIBUTED,WorkEvidence.read(source,issue,null).labels().getFirst().origin());}
    @Test void repeatedCursorCannotProveAttribution(){Source source=new Source();source.audit=n->new WorkPage<>(List.of(event(1)),n==3?null:"2");assertEquals(LabelEvent.Origin.UNATTRIBUTED,WorkEvidence.read(source,issue,null).labels().getFirst().origin());assertEquals(2,source.pages);}
    @Test void adapterConstructionFailureIsUnavailable(){assertEquals("tracker_unavailable",WorkEvidence.collect(()->{throw new WorkSourceException("TEST-private-error");},issue,null).failure());}
    @Test void aRateLimitNamesItsResetWhicheverReadMeetsIt(){
        Instant reset=Instant.ofEpochSecond(1000);
        Source first=new Source();first.fetch=n->new WorkSource.Fetch.Unavailable("TEST-limit",reset);
        Source second=new Source();second.fetch=n->n==1?new WorkSource.Fetch.Found(ticket(issue,Set.of("TEST-label"))):new WorkSource.Fetch.Unavailable("TEST-limit",reset);
        Source audit=new Source();audit.audit=n->{throw new WorkSourceException("TEST-limit",reset);};
        for(WorkEvidence evidence:List.of(WorkEvidence.read(first,issue,null),WorkEvidence.read(second,issue,null),WorkEvidence.read(audit,issue,event(1)),
                WorkEvidence.collect(()->{throw new WorkSourceException("TEST-limit",reset);},issue,null))) {
            assertEquals("tracker_rate_limited",evidence.failure());assertEquals(reset,evidence.retryAt());assertTrue(evidence.labels().isEmpty());
        }
    }
    @Test void aReadingCountsItsRequestsAndSaysThatTheAuditFailed(){
        Source source=new Source();WorkEvidence whole=WorkEvidence.read(source,issue,null);
        assertEquals(3,whole.reading().requests());assertFalse(whole.reading().auditFailed());
        source.audit=n->{throw new WorkSourceException("TEST-outage");};
        assertTrue(WorkEvidence.read(source,issue,null).reading().auditFailed());
    }
    /** Two answered requests and the one that never answers. The budget of a scan must hold them all. */
    @Test void aReadThatDoesNotEndCostsWhatItSent(){
        Source source=new Source();source.audit=n->n<30?new WorkPage<>(List.of(event(n)),Integer.toString(n+1)):null;
        source.fetch=n->{if(n==1)return new WorkSource.Fetch.Found(ticket(issue,Set.of("TEST-label")));throw new IllegalStateException("TEST-lost");};
        WorkEvidence lost=WorkEvidence.collect(()->source,issue,null);
        assertEquals("tracker_unavailable",lost.failure());assertEquals(22,lost.reading().requests());
        assertEquals(0,WorkEvidence.collect(()->{throw new WorkSourceException("TEST-private-error");},issue,null).reading().requests());
    }
    /** Another read of a history that is too long ends at the same page, so it is no outage and no change of policy. */
    @Test void aHistoryThatIsTooLongIsNamedAndIsNotAnOutage(){
        Source pages=new Source();pages.audit=n->new WorkPage<>(List.of(event(n)),Integer.toString(n+1));
        Source events=new Source();events.audit=n->new WorkPage<>(java.util.stream.IntStream.rangeClosed(1,2001).mapToObj(this::event).toList(),null);
        for(Source source:List.of(pages,events)) {
            WorkEvidence cut=WorkEvidence.read(source,issue,null);
            assertNull(cut.failure());assertFalse(cut.reading().auditFailed());
            assertEquals("label_audit_too_long",cut.orUnanswered().failure());assertNull(cut.orReadAgain().failure());
        }
        assertFalse(WorkEvidence.TRANSIENT.contains(WorkEvidence.AUDIT_TOO_LONG));
    }
    @Test void aRepeatedCursorIsAnAuditThatDidNotAnswer(){
        Source source=new Source();source.audit=n->new WorkPage<>(List.of(event(1)),"2");
        assertTrue(WorkEvidence.read(source,issue,null).reading().auditFailed());
    }
    @Test void anAuditThatDidNotAnswerIsNoAnswerForACallerThatDecides(){
        Source source=new Source();assertNull(WorkEvidence.read(source,issue,null).orUnanswered().failure());
        source.audit=n->{throw new WorkSourceException("TEST-outage");};
        WorkEvidence unanswered=WorkEvidence.read(source,issue,null).orUnanswered();
        assertEquals("tracker_unavailable",unanswered.failure());assertTrue(unanswered.labels().isEmpty());
    }
    WorkIssueLocation otherIssue(){return new WorkIssueLocation(new WorkIssueRef(ref.type(),ref.origin(),ref.projectId(),"50002"),"43",issue.link());}
}
