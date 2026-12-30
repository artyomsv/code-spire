package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.test.junit.*;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkDeliveryFixture extends WorkPreparedFixture {
    @Inject WorkDelivery delivery;
    @Inject WorkRunTransport runTransport;
    @Inject RunResultSaga saga;
    @Inject FactoryRunProjection runs;
    @Inject WorkItemControl control;
    final List<RunCommand.PublishWorkRun> permits=new ArrayList<>();
    final List<String> cancelled=new ArrayList<>();
    RunLaunch.Outcome publicationOutcome=new RunLaunch.Dispatched();
    String pulls(){return "/repos/"+scope+"/pulls";}

    @BeforeEach void priorPhaseDriver() {
        QuarkusMock.installMockForType(new WorkPublicationTransport(){
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command){
                try {assertEquals(1,count("SELECT count(*) FROM work_delivery_effect WHERE run_id=? AND state='publishing' AND permit IS NOT NULL",command.runId()),"The claim precedes the control write");}
                catch(Exception failure){throw new AssertionError(failure);}
                permits.add(command);return publicationOutcome;
            }
            @Override public void cancel(String id){cancelled.add(id);}
        },WorkPublicationTransport.class);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("[]")));
    }
    String buildForVerification(String profileName) throws Exception {
        return buildForVerification(profileName, 55);
    }
    String buildForVerification(String profileName, int number) throws Exception {
        String id=admit(profileName,number);register(id);
        if("assisted".equals(profileName)) {
            var gate=store.load(id).gate();assertNotNull(gate);
            assertEquals(200,transitions.answer(gate.id(),gate.version(),"TEST-approve-plan",true,"TEST prepared evidence","TEST-delivery-admin").status());
        }
        dispatcher.drain();var command=heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(),command.work(),"b".repeat(40),List.of("TEST-result"),Map.of("INPUT",7L),9));
        assertEquals("verify",store.load(id).phase());assertEquals("active",store.load(id).workflowStatus());return id;
    }
    UUID verify(String id) {
        UUID attempt=verifyPassed(id);
        assertEquals("active",store.load(id).workflowStatus());
        return attempt;
    }
    void publisherFinished(String id) {
        var execution=store.load(id).progress().execution();var run=runs.find(execution.runId()).orElseThrow();
        saga.on(new RunResult.RunFinished(run.runId(),"refs/heads/"+run.branch(),List.of("TEST-result"),List.of(),Map.of("INPUT",7L),false, List.of()));
    }
    void disableDelivery() {
        var high=profiles.get("autonomous");UUID lower=UUID.randomUUID();extraProfiles.add(lower);
        var modes=new EnumMap<WorkPolicy.Phase,String>(high.modes());modes.put(WorkPolicy.Phase.DELIVER,"off");
        policies.createVersion(new WorkPolicy.Profile(lower,"TEST-no-delivery-"+lower,1,1_000_000_492,modes,high.limits()));
        var policy=policies.get(repository);Map<String,WorkPolicyRegistry.Pin> mappings=new HashMap<>();
        policy.mappings().forEach((key,p)->mappings.put(key,new WorkPolicyRegistry.Pin(p.id(),p.version())));
        policies.save(repository,new WorkPolicyRegistry.Input(policy.revision(),new WorkPolicyRegistry.Pin(lower,1),mappings));
        assertTrue(sources.get(source).orElseThrow().enabled());
        assertTrue(sources.get(source).orElseThrow().allowedActors().contains("900123"));
    }
    String proposed(boolean draft){return "{\"number\":901,\"html_url\":\"https://forge.example.test/TEST-pull/901\",\"draft\":"+draft+"}";}
}
