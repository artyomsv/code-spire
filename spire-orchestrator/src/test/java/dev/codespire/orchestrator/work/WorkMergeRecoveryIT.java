package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.pipeline.DomainEventSink;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryInput;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.*;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;


@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkMergeRecoveryIT extends WorkLandFixture {
    @Test void anUncertainMergeIsRecoveredByReadingNeverResent() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();
        assertEquals("uncertain",effect(id,"state"));assertEquals("active",store.load(id).workflowStatus());
        // GitHub finished the merge after its edge gave up; the next pass only reads, and records the factory's merge.
        mergedBy(FACTORY_ID);land.drain();
        assertEquals(1,merges());landed(id);
        assertEquals(WorkLanding.FACTORY,store.load(id).progress().execution().landing().mergedBy());
    }
    // An uncertain merge proves nothing about who merged: GitHub names the merger, and a person's merge stays the person's (A2).
    @Test void anUncertainMergeFoundMadeByAPersonRecordsThePerson() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        mergedBy("900777");land.drain();
        landed(id);assertEquals("900777",store.load(id).progress().execution().landing().mergedBy());
        assertEquals("unknown",store.load(id).progress().execution().landing().method(),"a person's merge does not report its method");
    }
    // Review of slice 9: the method is kept on the row when the merge is claimed, so a lost answer recovered after the
    // repository's setting changed records the method that was sent, not the one saved now.
    @Test void anUncertainMergeRecordsTheMethodItSent() throws Exception {
        factoryIdentity(FACTORY_ID);
        landSettings.save(repository,new LandSettings.Input(landSettings.get(repository).revision(),"squash","comment",3),"TEST-land-admin");
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();
        assertEquals("uncertain",effect(id,"state"));assertEquals("squash",effect(id,"method"));
        landSettings.save(repository,new LandSettings.Input(landSettings.get(repository).revision(),"rebase","comment",3),"TEST-land-admin");
        mergedBy(FACTORY_ID);land.drain();
        landed(id);assertEquals("squash",store.load(id).progress().execution().landing().method());
    }
    // The merge was pinned to the approved head, so a merge at any other head is not the factory's, whoever GitHub names.
    @Test void anUncertainMergeFoundAtAnotherHeadIsNotTheFactorys() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("closed",true,MOVED,"unknown",FACTORY_ID))));checks(MOVED,null);
        land.drain();
        landed(id);
        WorkLanding landing=store.load(id).progress().execution().landing();
        assertEquals(FACTORY_ID,landing.mergedBy());assertEquals(MOVED,effect(id,"merged_head"));
    }
    // GitHub finishing a lost merge must not be overtaken by a resume: the new generation would build the merged work again (§7.9).
    @Test void aResumeIsRefusedWhileAMergeMayHaveHappened() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        control.suspend(id,"github","TEST-land-push-3","900555",HEAD);
        assertEquals("suspended",store.load(id).workflowStatus());
        long revision=store.history(id).size();long generation=store.load(id).generation();
        var outcome=transitions.resumeControlled(id,revision,transitions.observe(store.load(id)),"TEST-operator","TEST-note",HEAD);
        assertEquals(409,outcome.status());assertEquals("readmission_merge_unconfirmed",outcome.reason());
        assertEquals(revision,store.history(id).size());assertEquals(generation,store.load(id).generation());
        mergedBy("900777");land.drain();
        assertEquals(1,landings(id));landed(id);
    }
    @Test void aReadmitIsRefusedWhileAMergeMayHaveHappened() throws Exception {
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        WorkItemEvent item=store.load(id);
        append(id,WorkItemLifecycle.state(item,"stopped","gate_rejected","GATE_RESOLVED",null,item.progress().reserve(false)));
        long revision=store.history(id).size();
        given().contentType("application/json").body(new WorkItemResource.Resume(revision,true))
                .post("/api/work-items/"+id+"/resume").then().statusCode(409).body("reason",is("readmission_merge_unconfirmed"));
        assertEquals(revision,store.history(id).size());assertEquals(1,store.load(id).generation());
    }
}
