package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.work.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkGateChannelFixture extends WorkPolicyFixture {
    @Inject WorkGateChannels channels;
    @Inject WorkItemControl control;
    @Inject WorkActivityConsumer consumer;
    @Inject dev.codespire.orchestrator.factory.FixPermissionService permissions;
    UUID reviewer;
    String recordedFactory="900001";
    static final String HEAD="b".repeat(40),OLD_HEAD="a".repeat(40),BRANCH="TEST-work-branch";

    @AfterEach void deleteReviewer() throws Exception {
        if(reviewer!=null){execute("DELETE FROM repository_account WHERE account_id=?",reviewer);execute("DELETE FROM scm_provider WHERE id=?",reviewer);}
    }
    WorkGate planGate() throws Exception {
        configureClamp();var running=startSpecification();assertEquals(200,transitions.complete(itemId,completed(running)).status());
        var item=store.load(itemId);assertEquals("waiting_approval",item.workflowStatus());return item.gate();
    }
    WorkSourceDelivery comment(String text,String actor,String key)throws Exception {
        var root=mapper.createObjectNode().put("action","created");root.set("issue",ticket());
        root.putObject("repository").put("id",10001).put("full_name",scope);
        var comment=root.putObject("comment").put("id",70001).put("body",text);comment.putObject("user").put("id",Long.parseLong(actor));
        byte[] body=mapper.writeValueAsBytes(root);var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        var signal=new dev.codespire.worksource.github.GitHubWorkIngress(SECRET,mapper).translate(Map.of("X-GitHub-Event","issue_comment",
                "X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(body))),body,forge.baseUrl()).getFirst();
        return new WorkSourceDelivery(repository,source,UUID.randomUUID(),1,"github",forge.baseUrl(),sources.get(source).orElseThrow().repository(),
                key,signal);
    }
    String command(WorkGate gate) {return "/approve "+gate.id()+" "+gate.generation()+" "+(gate.artifact()==null?"-":gate.artifact());}
    long resolved() {return store.history(itemId).stream().map(e->(WorkItemEvent)e.payload()).filter(e->"GATE_RESOLVED".equals(e.milestone())).count();}

    void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(()->{try(var c=dataSource.getConnection()){store.appendDecision(c,store.history(itemId),item,"TEST-fixture");}
            catch(Exception failure){throw new IllegalStateException(failure);}});
    }
}
