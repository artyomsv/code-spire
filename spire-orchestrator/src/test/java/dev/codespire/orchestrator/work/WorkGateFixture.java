package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.work.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkGateFixture extends WorkPolicyFixture {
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
    long resolved() {return store.history(itemId).stream().map(e->(WorkItemEvent)e.payload()).filter(e->"GATE_RESOLVED".equals(e.milestone())).count();}

    WorkGate planGate() throws Exception {
        configureClamp();var running=startSpecification();assertEquals(200,transitions.complete(itemId,completed(running)).status());
        var item=store.load(itemId);assertEquals("waiting_approval",item.workflowStatus());return item.gate();
    }
    String command(WorkGate gate) {return "/approve "+gate.id()+" "+gate.generation()+" "+(gate.artifact()==null?"-":gate.artifact());}

    /** A comment on the ticket as GitHub sends it; {@code createdAt} null leaves its time out. */
    record TicketComment(long id,String text,String actor,java.time.Instant createdAt) {}

    WorkSourceDelivery comment(String text,String actor,String key)throws Exception {
        return comment(new TicketComment(70001,text,actor,null),key);
    }
    WorkSourceDelivery comment(TicketComment written,String key)throws Exception {
        var root=mapper.createObjectNode().put("action","created");root.set("issue",ticket());
        root.putObject("repository").put("id",10001).put("full_name",scope);
        var comment=root.putObject("comment").put("id",written.id()).put("body",written.text());
        comment.putObject("user").put("id",Long.parseLong(written.actor()));
        if(written.createdAt()!=null)comment.put("created_at",written.createdAt().toString());
        byte[] body=mapper.writeValueAsBytes(root);var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        var signal=new dev.codespire.worksource.github.GitHubWorkIngress(SECRET,mapper).translate(Map.of("X-GitHub-Event","issue_comment",
                "X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(body))),body,forge.baseUrl()).getFirst();
        return new WorkSourceDelivery(repository,source,UUID.randomUUID(),1,"github",forge.baseUrl(),sources.get(source).orElseThrow().repository(),
                key,signal);
    }
    /** The replies waiting to be posted on the ticket. */
    long replies() throws Exception {
        return count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='reply'",itemId);
    }

    WorkGate landGate() throws Exception {
        reviewer=UUID.fromString(providers.create(new ProviderInput("TEST-reviewer-"+UUID.randomUUID(),"github",forge.baseUrl(),
                "bearer",null,"TEST-review-token","900002",true,List.of(),"TEST-renamed-reviewer",null,"REVIEWER")).id());
        var repo=repositories.get(repository).orElseThrow();
        repositories.update(repository,repo.revision(),new RepositoryInput("github",forge.baseUrl(),repo.workspace(),repo.slug(),true,reviewer,account));
        configureClamp();intake.accept(signed("900123"));var item=store.load(itemId);
        var binding=new WorkRunBinding(itemId,item.generation(),UUID.randomUUID(),"c".repeat(64));
        WorkVerification passed=new WorkVerification(UUID.randomUUID(),HEAD,WorkVerification.Outcome.PASSED,null,List.of(new WorkVerification.CheckResult("TEST-check",0,1,"")));
        WorkExecution execution=new WorkExecution("TEST-run",binding,HEAD,null,new PullRequestRef(42,forge.baseUrl()+"/"+scope+"/pull/42",false),"TEST-review").verified(passed);
        var gate=new WorkGate(UUID.randomUUID(),1,"OPEN","land",item.generation(),store.history(itemId).size()+1,item.policyRevision(),item.authority(),HEAD,
                java.time.Instant.now(),java.time.Instant.now().plusSeconds(3600),null,null,null,null);
        append(item.decision(item.policyRevision(),item.authority(),item.policy(),"land","waiting_approval","approval_required","GATE_OPENED",gate,item.progress().withExecution(execution))
                .controlled(new WorkControl("TEST-run",binding,BRANCH,recordedFactory,"900002",null,null,null)));
        approval("APPROVED",HEAD);
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/collaborators/TEST-person/permission")).willReturn(okJson("{\"permission\":\"write\",\"user\":{\"id\":900123}}")));
        return gate;
    }
    void approval(String state,String head) {
        String review="{\"id\":17,\"state\":\""+state+"\",\"commit_id\":\""+head+"\",\"user\":{\"id\":900123,\"type\":\"User\"}}";
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/pulls/42/reviews/17")).willReturn(okJson(review)));
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/pulls/42/reviews?per_page=100&page=1")).willReturn(okJson("["+review+"]")));
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/pulls/42")).willReturn(okJson("{\"number\":42,\"state\":\"open\",\"merged\":false,\"head\":{\"ref\":\""+BRANCH+"\",\"sha\":\""+HEAD+"\"},\"base\":{\"ref\":\"main\"}}")));
    }
    IntegrationEvent.RepositoryActivity event(String kind,String actor) {
        return new IntegrationEvent.RepositoryActivity(sources.get(source).orElseThrow().repository(),kind,actor,"refs/heads/"+BRANCH,HEAD,42,"17",
                "comment".equals(kind)?"70017":null,false);
    }
    void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(()->{try(var c=dataSource.getConnection()){store.appendDecision(c,store.history(itemId),item,"TEST-fixture");}
            catch(Exception failure){throw new IllegalStateException(failure);}});
    }
}
