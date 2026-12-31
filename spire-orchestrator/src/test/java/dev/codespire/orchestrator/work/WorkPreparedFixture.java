package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.worksource.*;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import java.sql.*;
import java.net.URI;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real assembly and database claims; only the final worker transport is explicitly TEST-only. */
abstract class WorkPreparedFixture extends WorkFixture {
    @Inject WorkTicketClosure ticketClosure;

    boolean externalClose(String id) {
        var location = store.load(id).issue();
        var binding = ticketClosure.beforeRead(sources.get(source).orElseThrow(), policies.get(repository).revision(), location.ref());
        var closed = new WorkTicket(location, "TEST-title", "", "closed", Set.of(), null, java.time.Instant.now(), WorkTicket.State.CLOSED);
        return ticketClosure.reconcile(binding, new WorkSource.Fetch.Found(closed));
    }

    @Inject WorkItemTransitions transitions;
    @Inject WorkArtifacts artifacts;
    @Inject WorkRunDispatcher builds;
    @Inject FactoryQueueRows queueRows;
    @Inject FactorySlots factorySlots;
    /** The builds alone, whatever else waits. */
    EffectDrain dispatcher;
    @Inject HarnessCredentialPool pool;
    @Inject FactoryConfig factoryConfig;
    @Inject RunLaunch actualLaunch;
    final List<RunCommand.ExecuteRun> dispatched=new ArrayList<>();
    final List<RunCommand.ExecuteWorkRun> heldCommands=new ArrayList<>();
    /** Where each run went, by run id, and each check, by its attempt. */
    final Map<String,RunTarget> targets=new HashMap<>();
    /** Every verify sent to the run worker; the real dispatcher claims, only the bus is a TEST boundary (M4). */
    final List<RunCommand.VerifyWork> verifies=new ArrayList<>();
    @Inject WorkVerifyDispatcher checks;
    /** The checks alone, whatever else waits. */
    EffectDrain verifier;
    @Inject WorkVerifyResults verifyResults;
    static final List<String> CHECKS=List.of("TEST-check");
    final Map<String,WorkPolicy.Profile> profiles=new LinkedHashMap<>();
    final String model="TEST-prepared-"+UUID.randomUUID();
    final UUID modelId=UUID.randomUUID();
    UUID credential;
    boolean publicationSupported=true;
    IllegalStateException brokerFailure;
    String specification="TEST-existing tracker specification: implement the named prepared task.";
    String plan;
    static final String BASE="a".repeat(40);
    /** What the chart asks for. The topic of the test broker has as many as the broker gives by itself. */
    static final int PARTITIONS=12;

    @BeforeEach void knowThePartitions() {QuarkusMock.installMockForType(TestTopics.of(PARTITIONS),WorkTopic.class);}

    /** Lose the first claimant and wake it again while its replacement holds a new claim. */
    void interruptFirstClaim(WorkDispatch.Kind expected) {
        WorkDispatch boundary = new WorkDispatch() {
            Coordinates lost;

            @Override boolean authorize(Coordinates send) {
                if (send.kind() != expected) return super.authorize(send);
                if (lost == null) {
                    lost = send;
                    throw new IllegalStateException("TEST-authorization failed");
                }
                assertNotEquals(lost.token(), send.token());
                assertFalse(super.authorize(lost));
                return super.authorize(send);
            }
        };
        boundary.store = store;
        boundary.dataSource = dataSource;
        QuarkusMock.installMockForType(boundary, WorkDispatch.class);
    }

    /** Let Stop commit after the durable claim but before the transport gets permission. */
    void stopBeforeSend(WorkItemControl control, WorkDispatch.Kind expected) {
        WorkDispatch boundary = new WorkDispatch() {
            @Override boolean authorize(Coordinates send) {
                String id = send.id();
                assertEquals(expected, send.kind());
                var stop = control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-admin", "TEST-stop"));
                assertEquals(200, stop.status(), stop.reason());
                return super.authorize(send);
            }
        };
        boundary.store = store;
        boundary.dataSource = dataSource;
        QuarkusMock.installMockForType(boundary, WorkDispatch.class);
    }

    @BeforeEach void prepareFixture() throws Exception {
        dispatcher=EffectDrain.ofBuilds(queueRows,builds);verifier=EffectDrain.ofChecks(queueRows,checks);
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override public void dispatch(RunCommand command, RunTarget target) {
                try { assertEquals(1,count("SELECT count(*) FROM work_run_effect e JOIN factory_run r ON r.run_id=e.run_id WHERE e.run_id=? AND e.state='uncertain' AND r.work_item_id=e.work_item_id",command.runId()),"The associated claim must be committed before dispatch"); }
                catch(SQLException failure){throw new AssertionError(failure);}
                var held=assertInstanceOf(RunCommand.ExecuteWorkRun.class,command);
                heldCommands.add(held);dispatched.add(held.execution());targets.put(command.runId(),target);
                if(brokerFailure!=null)throw brokerFailure;
            }
            @Override public void control(RunCommand command){onControl(command);}
        },RunCommandEmitter.class);
        QuarkusMock.installMockForType(new WorkRunTransport() {
            @Override public boolean available(){return publicationSupported && super.available();}
            @Override public RunLaunch.Outcome dispatch(RunCommand.ExecuteWorkRun command, RunTarget target) {
                // The real held-command launcher runs; only the final broker emitter is a TEST boundary.
                assertTrue(publicationSupported);return actualLaunch.launch(command,target);
            }
        },WorkRunTransport.class);
        QuarkusMock.installMockForType(new WorkVerifyTransport() {
            @Override public RunLaunch.Outcome dispatch(RunCommand.VerifyWork command, RunTarget target) {
                try { assertEquals(1,count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='uncertain'",command.attemptId()),"The verify claim must be committed before dispatch"); }
                catch(SQLException failure){throw new AssertionError(failure);}
                verifies.add(command);targets.put(command.attemptId().toString(),target);return new RunLaunch.Dispatched();
            }
        },WorkVerifyTransport.class);
        credential=TestPoolKeys.add("TEST-prepared-pool-"+UUID.randomUUID(), "openai", "TEST-prepared-key");
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("INSERT INTO llm_model(id,type,name,label,pricing_mode) VALUES (?,'openai',?,?,'UNMETERED')")) {
            ps.setObject(1,modelId);ps.setString(2,model);ps.setString(3,model);ps.executeUpdate();
        }
        for(String name:List.of("suggest","assisted","autonomous","autonomous-draft","autonomous-land","autonomous-review-approve","autonomous-land-review-approve","autonomous-one-run","autonomous-two-runs")) {
            var modes=new EnumMap<WorkPolicy.Phase,String>(WorkPolicy.Phase.class);
            for(var phase:WorkPolicy.Phase.values())modes.put(phase,switch(phase){case DELIVER->"pr";case LAND->"auto_if_green";default->"auto";});
            if(name.equals("suggest"))for(var phase:List.of(WorkPolicy.Phase.BUILD,WorkPolicy.Phase.VERIFY,WorkPolicy.Phase.REVIEW,WorkPolicy.Phase.DELIVER,WorkPolicy.Phase.LAND))modes.put(phase,"off");
            // Autonomous, but delivered as a draft: the review step must mark it ready (item #41, 2026-10-08).
            if(name.equals("autonomous-draft"))modes.put(WorkPolicy.Phase.DELIVER,"draft_pr");
            // Autonomous up to land, which waits for an operator's approval: the only land mode that merges (M4 land).
            if(name.equals("autonomous-land"))modes.put(WorkPolicy.Phase.LAND,"approve");
            // Review approve: the only Review mode but auto that observes a review, and in which a blocking review waits for a
            // person, as every mode did before the review fix loop (artyomsv/code-spire#623).
            if(name.equals("autonomous-review-approve"))modes.put(WorkPolicy.Phase.REVIEW,"approve");
            // Two builds: the first one and one retry of it. A repair of the pull request does not count here.
            if(name.equals("autonomous-two-runs") || name.equals("autonomous-one-run"))modes.put(WorkPolicy.Phase.LAND,"approve");
            if(name.equals("autonomous-land-review-approve")){modes.put(WorkPolicy.Phase.LAND,"approve");modes.put(WorkPolicy.Phase.REVIEW,"approve");}
            if(name.equals("assisted")){modes.put(WorkPolicy.Phase.PLAN,"approve");modes.put(WorkPolicy.Phase.DELIVER,"draft_pr");modes.put(WorkPolicy.Phase.LAND,"approve");}
            UUID id=UUID.randomUUID();extraProfiles.add(id);
            profiles.put(name,policies.createVersion(new WorkPolicy.Profile(id,"TEST-"+name+"-"+id,1,1_000_000_401+profiles.size(),modes,
                    new WorkPolicyLimits(3600,name.equals("autonomous-one-run")?1:name.equals("autonomous-two-runs")?2:5,20,7200,2_000_000,40,Set.of("TEST-sensitive/**")))));
        }
        Map<String,WorkPolicyRegistry.Pin> mapping=new HashMap<>();profiles.forEach((name,p)->mapping.put("TEST-"+name,new WorkPolicyRegistry.Pin(p.id(),1)));
        policies.save(repository,new WorkPolicyRegistry.Input(1,new WorkPolicyRegistry.Pin(profiles.get("autonomous").id(),1),mapping));
        plan=mapper.writeValueAsString(Map.of("schemaVersion",1,"specificationSha256",WorkPreparation.digest(specification),"steps",List.of(Map.of("id","TEST-step","instruction","TEST-implement this one existing task"))));
        stubArtifact(71,57001,specification);stubArtifact(72,57002,plan);
    }
    void stubArtifact(int number,long stable,String body) {
        var value=mapper.createObjectNode().put("id",stable).put("number",number).put("repository_url",forge.baseUrl()+"/repos/"+scope)
                .put("html_url",forge.baseUrl()+"/"+scope+"/issues/"+number).put("title","TEST-artifact-"+number).put("body",body).put("state","open");value.putArray("labels");
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/issues/"+number)).willReturn(okJson(value.toString())));
    }
    String admit(String name,int number) throws Exception {
        var ref=new WorkIssueRef(WorkSourceType.GITHUB,forge.baseUrl(),"10001",Long.toString(50000+number));
        var location=new WorkIssueLocation(ref,Integer.toString(number),URI.create(forge.baseUrl()+"/"+scope+"/issues/"+number));
        var sourceRow=sources.get(source).orElseThrow();String id=WorkItemIds.of(sourceRow.scm(),sourceRow.forgeOrigin(),sourceRow.repository(),ref);extraItems.add(id);
        var ticket=mapper.createObjectNode().put("id",50000+number).put("number",number).put("repository_url",forge.baseUrl()+"/repos/"+scope)
                .put("html_url",location.link().toString()).put("title","TEST-prepared-task").put("body","TEST-identical task").put("state","open");ticket.putArray("labels").add("TEST-"+name);
        String endpoint="/repos/"+scope+"/issues/"+number;
        forge.stubFor(get(urlEqualTo(endpoint)).willReturn(okJson(ticket.toString())));
        var event=mapper.createObjectNode().put("id",100+number).put("event","labeled").put("created_at","2026-09-14T00:00:00Z");event.putObject("label").put("name","TEST-"+name);event.putObject("actor").put("id",900123);
        forge.stubFor(get(urlEqualTo(endpoint+"/timeline?per_page=100&page=1")).willReturn(okJson(mapper.createArrayNode().add(event).toString())));
        var evidence=WorkEvidence.collect(()->sources.client(sourceRow),location,null);
        assertNull(evidence.failure());store.reconcile(sourceRow,policies.get(repository).revision(),evidence,"TEST-prepared-intake-"+number);
        return id;
    }
    /** The next intake pass reads the item's ticket again, as after a saved policy. */
    void observedAgain(String id) {
        WorkIssueLocation ticket=store.load(id).issue();var sourceRow=sources.get(source).orElseThrow();
        var evidence=WorkEvidence.collect(()->sources.client(sourceRow),ticket,null);assertNull(evidence.failure());
        assertEquals(id,store.reconcile(sourceRow,policies.get(repository).revision(),evidence,"TEST-observed-again-"+UUID.randomUUID()));
    }
    WorkPreparation preparation(String actor) {
        var row=sources.get(source).orElseThrow();
        return new WorkPreparation(artifacts.resolve(row,"71").artifact(),artifacts.resolve(row,"72").artifact(),"main",BASE,"codex",model,actor,
                WorkPreparation.VERIFY_BINDING,null,null,CHECKS,60);
    }
    /** What the run worker reports for a verify: every check exited 0 (M4). */
    dev.codespire.contract.event.RunVerification.RunWorkVerified passed(RunCommand.VerifyWork command) {
        var checks=command.commands().stream().map(c->new dev.codespire.contract.work.WorkVerification.CheckResult(c,0,1,"TEST-tail")).toList();
        return result(command,dev.codespire.contract.work.WorkVerification.Outcome.PASSED,null,checks);
    }
    dev.codespire.contract.event.RunVerification.RunWorkVerified failed(RunCommand.VerifyWork command) {
        return result(command,dev.codespire.contract.work.WorkVerification.Outcome.FAILED,"check_failed",
                List.of(new dev.codespire.contract.work.WorkVerification.CheckResult(command.commands().getFirst(),1,1,"TEST-tail")));
    }
    dev.codespire.contract.event.RunVerification.RunWorkVerified unverified(RunCommand.VerifyWork command,String reason) {
        return result(command,dev.codespire.contract.work.WorkVerification.Outcome.UNVERIFIED,reason,List.of());
    }
    private dev.codespire.contract.event.RunVerification.RunWorkVerified result(RunCommand.VerifyWork command,dev.codespire.contract.work.WorkVerification.Outcome outcome,
                                                                               String reason,List<dev.codespire.contract.work.WorkVerification.CheckResult> checks) {
        return new dev.codespire.contract.event.RunVerification.RunWorkVerified(command.runId(),command.work(),
                new dev.codespire.contract.work.WorkVerification(command.attemptId(),command.head(),outcome,reason,checks));
    }
    /** Sends the started verify and reports it passed, as the run worker would. @return the delivery attempt */
    UUID verifyPassed(String id) {
        verifier.drain();verifyResults.apply(passed(verifies.getLast()));
        assertEquals("deliver",store.load(id).phase());
        return store.load(id).progress().attemptId();
    }
    /**
     * One run worker with {@code slots} for this test's repository. The rows that other tests left behind may hold some
     * too, so it gets those on top. {@link #cleanWork} forgets it, because with no worker known there is no gate.
     */
    void workerWithSlots(int slots) throws SQLException {
        FactorySlots.Usage usage=factorySlots.usage();
        executeWith("DELETE FROM run_worker");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at) VALUES ('TEST-run-worker','DOCKER',?,1,now())",
                slots+usage.inUse()-usage.byRepository().getOrDefault(repository,0));
    }
    /** The turn of a real pass, which asks what {@link WorkTopic} is now. */
    static FactoryTurn turnOfAPass(UUID attempt) {
        return new FactoryTurn(attempt,counts->true,io.quarkus.arc.Arc.container().instance(WorkTopic.class).get().forOnePass());
    }
    /** For the moment of the question: whether the ticket was read since the last reset of the forge, and whether a claim is open. */
    String momentOfTheQuestion(int ticket) {
        int reads=forge.findAll(getRequestedFor(urlEqualTo("/repos/"+scope+"/issues/"+ticket))).size();
        return (reads>0?"after":"before")+" the ticket, "+(io.quarkus.narayana.jta.QuarkusTransaction.isActive()?"in":"outside")+" the claim";
    }
    int slotsInUse() {return factorySlots.usage().byRepository().getOrDefault(repository,0);}
    /** What waits for a slot in this test's repository. */
    /** No control topic, unless a test takes the commands itself. */
    void onControl(RunCommand command) {throw new IllegalStateException("TEST has no control topic");}
    List<FactoryOrder.Kind> queueKinds() {
        return queueRows.pending().stream().filter(row->repository.equals(row.repositoryId())).map(FactoryOrder.Pending::kind).toList();
    }
    /** Sends the waiting fix of an item. It continues the item, so it goes before the first builds of other items. */
    void drainFix() {
        assertEquals(List.of(FactoryOrder.Kind.CONTINUATION),queueKinds());
        dispatcher.drain();
    }
    void register(String id) {
        var outcome=transitions.prepare(id,store.history(id).size(),preparation("TEST-prepared-admin"));assertEquals(200,outcome.status(),outcome.reason());
    }
    /** Ordinary plan and review gates stop on stale consent, even with the same selection. */
    void assertStaleApprovalStops(String id, String phase) {
        WorkItemEvent waiting = store.load(id);
        WorkGate gate = waiting.gate();
        assertEquals(phase, gate.phase());
        assertEquals("OPEN", gate.state());
        addUnusedMapping();
        int revision = store.history(id).size();
        io.restassured.RestAssured.given().contentType("application/json")
                .body(new WorkGateResource.Revision(gate.version(), "TEST-refresh", null))
                .post("/api/approvals/" + gate.id() + "/refresh-land").then().statusCode(409)
                .body("reason", org.hamcrest.Matchers.is("gate_changed"));
        assertEquals(revision, store.history(id).size());

        WorkItemTransitions.Outcome answer = transitions.answer(gate.id(), gate.version(), "TEST-stale", true, null, "TEST-admin");
        assertEquals(409, answer.status());
        assertEquals("policy_changed_requires_new_decision", answer.reason());
        WorkItemEvent stopped = store.load(id);
        assertEquals(revision + 1, store.history(id).size());
        assertEquals("GATE_SUPERSEDED", stopped.milestone());
        assertEquals(answer.reason(), stopped.reason());
        assertEquals(phase, stopped.phase());
        assertEquals("stopped", stopped.workflowStatus());
        assertEquals(gate.id(), stopped.gate().id());
        assertEquals("SUPERSEDED", stopped.gate().state());
        assertEquals(waiting.progress().reserve(false), stopped.progress());
        assertEquals(waiting.draft(), stopped.draft());
        assertEquals(waiting.preparation(), stopped.preparation());
    }

    void saveCeiling(String name) {
        var policy = policies.get(repository);
        Map<String, WorkPolicyRegistry.Pin> mapping = new HashMap<>();
        policy.mappings().forEach((label, profile) -> mapping.put(label, new WorkPolicyRegistry.Pin(profile.id(), profile.version())));
        policies.save(repository, new WorkPolicyRegistry.Input(policy.revision(),
                new WorkPolicyRegistry.Pin(profiles.get(name).id(), 1), mapping));
    }
    long runCount(String id) throws Exception {return count("SELECT count(*) FROM factory_run WHERE work_item_id=?",id);}
    @Override @AfterEach void cleanWork() throws Exception {
        try {super.cleanWork();}
        finally {executeWith("DELETE FROM run_worker");if(credential!=null)pool.remove(credential);execute("DELETE FROM llm_model WHERE id=?",modelId);}
    }
}
