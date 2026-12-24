package dev.codespire.orchestrator.work;

import dev.codespire.worksource.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real aggregate and receipts; the port supplies TEST authenticated comment pages. */
@QuarkusTest
class WorkActivityPollerIT extends WorkPolicyFixture {
    @Inject WorkActivityPoller poller;
    WorkSourceRegistry original;
    final List<WorkSourceActivity> activities=new ArrayList<>();
    boolean supported=true;
    String next;
    int reads;
    int clientsBuilt;
    int issueReads, timelineReads;
    boolean typeMayPoll=true;
    Runnable onTypeCheck=()->{};
    Runnable duringRead=()->{};
    Instant whileIdle;
    @BeforeEach void comments() throws Exception {
        configureClamp();
        assertEquals(itemId,store.reconcile(sources.get(source).orElseThrow(),policies.get(repository).revision(),
                new WorkEvidence(issue,List.of(),null),"TEST-discovery"));
        assertEquals("not_eligible",store.load(itemId).workflowStatus());
        whileIdle=Instant.now();
        var running=startSpecification();transitions.complete(itemId,completed(running));
        var target=io.quarkus.arc.ClientProxy.unwrap(poller);original=target.sources;
        target.sources=new WorkSourceRegistry() {
            @Override public Optional<Source> get(UUID id){return original.get(id);}
            // The fixture's source is a forge issue tracker; these tests stand for a tracker that polls.
            @Override public boolean mayPollActivities(Source source){onTypeCheck.run();return typeMayPoll;}
            @Override public WorkSource client(Source source){clientsBuilt++;return new WorkSource() {
                @Override public boolean pollsActivities(){return supported;}
                @Override public WorkPage<WorkSourceActivity> activities(WorkIssueLocation issue,String cursor){
                    assertEquals(store.load(itemId).issue(),issue);reads++;duringRead.run();return new WorkPage<>(List.copyOf(activities),next);
                }
                @Override public Set<Capability> capabilities(){return Set.of();}
                @Override public WorkPage<WorkIssueLocation> candidates(String cursor){throw new AssertionError("Not candidate intake");}
                @Override public Fetch fetch(WorkIssueLocation issue){issueReads++;throw new AssertionError("Not a ticket reader");}
                @Override public WorkPage<LabelEvent> labelEvents(WorkIssueLocation issue,String cursor){timelineReads++;throw new AssertionError("Not label intake");}
                @Override public String comment(WorkIssueLocation issue,String text,String key){throw new AssertionError("No tracker write");}
                @Override public void transition(WorkIssueLocation issue,String status,String key){throw new AssertionError("No tracker write");}
            };}
        };
    }
    @AfterEach void restore(){if(original!=null)io.quarkus.arc.ClientProxy.unwrap(poller).sources=original;}
    WorkSourceActivity answer(Instant occurred) {
        var gate=store.load(itemId).gate();return WorkSourceActivity.comment("TEST-polled-comment","900123",
                "/approve "+gate.id()+" "+gate.generation()+" -").at(occurred);
    }
    @Test void idleItemsCannotFillTheBatchOrBePolledDirectly() throws Exception {
        var registered=original.get(source).orElseThrow();
        long revision=policies.get(repository).revision();
        for(int number=100;number<120;number++) {
            var ref=new WorkIssueRef(registered.type(),registered.origin(),registered.projectId(),String.valueOf(50000+number));
            var location=new WorkIssueLocation(ref,String.valueOf(number),issue.link().resolve(String.valueOf(number)));
            String id=store.reconcile(registered,revision,new WorkEvidence(location,List.of(),null),"TEST-idle-"+number);
            assertNotNull(id);
            extraItems.add(id);
            assertEquals("not_eligible",store.load(id).workflowStatus());
        }
        // All twenty NULL timestamps precede this control regardless of the generated item ids.
        execute("UPDATE work_item SET activity_polled_at=now() WHERE id=?",itemId);
        activities.add(answer(Instant.now()));
        poller.drain();
        assertEquals(1,store.history(itemId).stream().map(e->(WorkItemEvent)e.payload())
                .filter(e->"GATE_RESOLVED".equals(e.milestone())).count());
        assertEquals(1,clientsBuilt);
        assertEquals(1,reads);
        poller.drain();
        poller.poll(extraItems.getFirst());
        assertEquals(2,clientsBuilt);
        assertEquals(2,reads); // The port also checks that every read is for the control.
        assertEquals(0,issueReads);
        assertEquals(0,timelineReads);
        assertEquals(20,count("SELECT count(*) FROM work_item WHERE source_id=? AND activity_polled_at IS NULL",source));
    }

    private void refuse(String phase,WorkGate gate,WorkProgress progress) {
        QuarkusTransaction.requiringNew().run(()->{
            try(var c=dataSource.getConnection()){
                WorkItemTransitions.lockItem(c,itemId);
                var item=store.load(itemId);
                var next=item.decision(item.policyRevision(),item.authority(),item.policy(),phase,"not_eligible",
                        phase+"_off","WORK_ITEM_REFUSED",gate,progress);
                store.appendDecision(c,store.history(itemId),next,"TEST-refusal-"+UUID.randomUUID());
            }catch(Exception failure){throw new IllegalStateException(failure);}
        });
    }

    @Test void anOpenGateKeepsARefusedItemPollableUntilSuperseded() {
        var item=store.load(itemId);
        var progress=item.progress().reserve(false);
        refuse(item.phase(),item.gate(),progress);
        poller.drain();
        assertEquals(1,reads);
        refuse(item.phase(),item.gate().resolve("SUPERSEDED",null,"TEST-ended",null),progress);
        poller.poll(itemId);
        poller.drain();
        assertEquals(1,clientsBuilt);
    }

    @Test void anItemThatGoesIdleAfterSelectionSkipsTheClientAndTimestamp() throws Exception {
        var item=store.load(itemId);
        onTypeCheck=()->refuse(item.phase(),item.gate().resolve("SUPERSEDED",null,"TEST-ended",null),
                item.progress().reserve(false));
        poller.drain();
        assertEquals("not_eligible",store.load(itemId).workflowStatus());
        assertEquals(0,clientsBuilt);
        assertEquals(1,count("SELECT count(*) FROM work_item WHERE id=? AND activity_polled_at IS NULL",itemId));
    }

    @Test void aReservedSlotOrStartedAttemptKeepsARefusedItemPollable() {
        var item=store.load(itemId);
        var ended=item.gate().resolve("SUPERSEDED",null,"TEST-ended",null);
        refuse("plan",ended,item.progress().reserve(true));
        poller.drain();
        assertEquals(1,reads);
        var started=item.progress().start(UUID.randomUUID(),"plan",Instant.now()).reserve(false);
        refuse("plan",ended,started);
        poller.drain();
        assertEquals(2,reads);
        refuse("plan",ended,started.finish(0,0,0));
        poller.drain();
        assertEquals(2,clientsBuilt);
    }

    @Test void liveRunAndDeliveredPullRequestIndependentlyKeepFinishedAttemptPollable() throws Exception {
        var item=store.load(itemId);
        var attempt=item.progress().attemptId();
        refuse("plan",item.gate().resolve("SUPERSEDED",null,"TEST-ended",null),item.progress().reserve(false));
        poller.drain();
        assertEquals(0,reads);

        String run=liveRun(item);
        poller.drain();
        assertEquals(1,reads);
        execute("UPDATE factory_run SET status='succeeded',ended_at=now() WHERE run_id=?",run);
        poller.drain();
        assertEquals(1,reads);

        executeWith("""
                INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state,permit,request)
                VALUES (?,?,?,?,'delivered',?,?)
                """,attempt,itemId,item.generation(),run,new byte[]{1},new byte[]{2});
        poller.drain();
        assertEquals(2,reads);
        execute("UPDATE work_delivery_effect SET state='refused' WHERE attempt_id=?",attempt);
        poller.drain();
        assertEquals(2,reads);
    }

    private String liveRun(WorkItemEvent item) throws Exception {
        var attempt=item.progress().attemptId();
        String run="TEST-run-"+UUID.randomUUID();
        executeWith("""
                INSERT INTO factory_run(run_id,provider_type,workspace,slug,subject,attempt,status,harness,model,
                    base_branch,base_commit,branch,work_item_id,work_item_generation,work_phase_attempt_id)
                VALUES (?,'github','TEST-work','TEST-repo','TEST-subject',1,'running','codex','TEST-model',
                    'main','TEST-base','spire/TEST-branch',?,?,?)
                """,run,itemId,item.generation(),attempt);
        return run;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void policyObservationsKeepCommentsDuringOutstandingWork(boolean pendingDelivery) throws Exception {
        var item=store.load(itemId);
        var ended=item.gate().resolve("SUPERSEDED",null,"TEST-ended",null);
        var progress=item.progress().reserve(false);
        refuse("plan",ended,progress);
        activities.add(WorkSourceActivity.comment("TEST-gap","900123","Earlier comment").at(Instant.now()));
        String run=liveRun(item);
        if(pendingDelivery) {
            executeWith("""
                    INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state)
                    VALUES (?,?,?,?,'pending')
                    """,progress.attemptId(),itemId,item.generation(),run);
            execute("UPDATE factory_run SET status='succeeded',ended_at=now() WHERE run_id=?",run);
        }
        refuse("plan",ended,progress);
        activities.add(WorkSourceActivity.comment("TEST-current","900123","Current comment").at(Instant.now()));
        refuse("plan",ended,progress);
        poller.poll(itemId);
        assertEquals("not_eligible",store.load(itemId).workflowStatus());
        assertEquals(0,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id='TEST-gap'",itemId));
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id='TEST-current'",itemId));
    }

    @Test void anOldResponseCannotSupersedeAGateOpenedDuringTheRead() throws Exception {
        var item=store.load(itemId);
        var gate=item.gate();
        var progress=item.progress().reserve(false);
        UUID replacement=UUID.randomUUID();
        activities.add(WorkSourceActivity.comment("TEST-old","900123","/approve").at(Instant.now()));
        duringRead=()->{
            refuse("plan",gate.resolve("SUPERSEDED",null,"TEST-ended",null),progress);
            refuse("plan",new WorkGate(replacement,1,"OPEN",gate.phase(),gate.generation(),
                    gate.itemRevision(),gate.policyRevision(),gate.authority(),gate.artifact(),
                    Instant.now(),gate.expiresAt(),null,null,null,null),progress);
        };
        poller.poll(itemId);
        assertEquals(replacement,store.load(itemId).gate().id());
        assertEquals("OPEN",store.load(itemId).gate().state());
        assertEquals(0,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=?",itemId));
        duringRead=()->{};
        poller.poll(itemId);
        assertEquals("OPEN",store.load(itemId).gate().state());
    }

    @Test void landOffStillHasAnOpenPullRequest() {
        var item=store.load(itemId);
        var binding=new WorkRunBinding(itemId,item.generation(),UUID.randomUUID(),"a".repeat(64));
        var pr=new PullRequestRef(901,forge.baseUrl()+"/"+scope+"/pull/901",false);
        var execution=new WorkExecution("TEST-run",binding,"b".repeat(40),null,null,pr,"TEST-review");
        refuse("land",item.gate().resolve("SUPERSEDED",null,"TEST-ended",null),
                item.progress().reserve(false).withExecution(execution));
        poller.drain();
        poller.poll(itemId);
        assertEquals(2,reads);
    }

    @Test void authenticatedPolledAnswerResolvesOnceAcrossRepeatedScans() {
        activities.add(answer(Instant.now()));poller.poll(itemId);poller.poll(itemId);
        assertEquals(1,store.history(itemId).stream().map(e->(WorkItemEvent)e.payload()).filter(e->"GATE_RESOLVED".equals(e.milestone())).count());
        assertNotEquals("suspended",store.load(itemId).workflowStatus());assertEquals(2,reads);
    }
    @Test void idleCommentCannotSupersedeGateOpenedAfterAdmission() throws Exception {
        activities.add(WorkSourceActivity.comment("TEST-idle","900123","/approve").at(whileIdle));
        poller.poll(itemId);
        assertEquals("OPEN",store.load(itemId).gate().state());
        assertEquals(0,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=?",itemId));
        activities.add(answer(Instant.now()));
        poller.poll(itemId);
        assertEquals(1,store.history(itemId).stream().map(e->(WorkItemEvent)e.payload())
                .filter(e->"GATE_RESOLVED".equals(e.milestone())).count());
    }
    @Test void commentBeforeAdmissionCannotAnswerCurrentGate() {
        activities.add(answer(store.history(itemId).getFirst().occurredAt().minusSeconds(1)));poller.poll(itemId);
        assertEquals("OPEN",store.load(itemId).gate().state());assertEquals(1,reads);
    }
    @Test void undatedCommentCannotAnswerCurrentGate() {
        activities.add(answer(null));poller.poll(itemId);assertEquals("OPEN",store.load(itemId).gate().state());assertEquals(1,reads);
    }
    @Test void unsupportedPollingNeverReadsComments() {
        supported=false;activities.add(answer(Instant.now()));poller.poll(itemId);assertEquals(0,reads);assertEquals("OPEN",store.load(itemId).gate().state());
    }
    @Test void aSourceTypeThatNeverPollsBuildsNoClient() {
        typeMayPoll=false;activities.add(answer(Instant.now()));poller.poll(itemId);
        assertEquals(0,clientsBuilt,"building a client costs a forge request");assertEquals(0,reads);
        assertEquals("OPEN",store.load(itemId).gate().state());
    }
    @Test void aSourceTypeThatMayPollStillAsksItsClient() {
        supported=false;poller.poll(itemId);assertEquals(1,clientsBuilt);assertEquals(0,reads);
    }
    @Test void repeatedCursorFailsVisiblyInsteadOfSpinning() {
        next="TEST-same-cursor";assertThrows(WorkSourceException.class,()->poller.poll(itemId));assertEquals(2,reads);
    }
}
