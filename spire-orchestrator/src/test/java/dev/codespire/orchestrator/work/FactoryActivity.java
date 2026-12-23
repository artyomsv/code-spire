package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.port.RawWebhook;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.scm.github.GitHubIngress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static org.junit.jupiter.api.Assertions.*;

/** Signed webhook fixtures shared by the gate, review and land tests. */
final class FactoryActivity {
    enum Action {
        REVIEW("pull_request_review","submitted"),
        INLINE("pull_request_review_comment","created"),
        CONVERSATION("issue_comment","created"),
        PUSH("push",null),
        SYNCHRONIZE("pull_request","synchronize"),
        EDITED("pull_request","edited");

        final String event,action;
        Action(String event,String action) {this.event=event;this.action=action;}
    }
    static final long BOT=900456, HUMAN=900123;
    static final String EXTERNAL="TEST external scanning finding";

    private final WorkFixture fixture;
    private final WorkActivityConsumer consumer;
    private final WorkItemEvent item;

    FactoryActivity(WorkFixture fixture,WorkActivityConsumer consumer,String id) {
        this.fixture=fixture;
        this.consumer=consumer;
        item=fixture.store.load(id);
    }

    String delivery(Action action,boolean bot,int number) throws Exception {
        return webhook(action.event,action.action,bot ? BOT : HUMAN,bot,number,EXTERNAL);
    }

    String webhook(String event,String action,long actor,boolean bot,int number,String content) throws Exception {
        var mapper=fixture.mapper;
        var root=mapper.createObjectNode();
        root.putObject("repository").put("full_name",fixture.scope);
        root.putObject("sender").put("id",actor).put("type",bot?"Bot":"User")
                .put("login",bot?"TEST-scanner[bot]":"TEST-person");
        if(action!=null)root.put("action",action);
        var execution=item.progress().execution();
        long pr=execution.pullRequest().number();
        if("push".equals(event)) {
            root.put("ref","refs/heads/"+item.control().branch()).put("after",execution.head());
        } else if("issue_comment".equals(event)) {
            root.putObject("issue").put("number",pr).putObject("pull_request");
        } else {
            var pull=root.putObject("pull_request").put("number",pr);
            pull.putObject("head").put("ref",item.control().branch()).put("sha",execution.head());
            if("closed".equals(action)) {
                boolean merged="merged".equals(content);
                pull.put("merged",merged);
                if(merged)pull.putObject("merged_by").put("id",HUMAN);
            }
        }
        if(event.endsWith("_comment"))root.putObject("comment").put("id",number).put("body",content);
        if("pull_request_review".equals(event))root.putObject("review").put("id",17).put("body",content)
                .put("state","APPROVED".equals(content)?"APPROVED":"COMMENTED");

        byte[] body=mapper.writeValueAsBytes(root);
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WorkFixture.SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        var raw=new RawWebhook(Map.of("X-GitHub-Event",event,
                "X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(body))),body);
        var ingress=new GitHubIngress(WorkFixture.SECRET,mapper,Set.of("fix"));
        assertTrue(ingress.verifySignature(raw));
        var activity=assertInstanceOf(IntegrationEvent.RepositoryActivity.class,ingress.activity(raw).getFirst());
        assertEquals(bot,activity.attribution().bot());
        return mapper.writeValueAsString(new RepositoryDelivery(fixture.repository,UUID.randomUUID(),1,"github",
                fixture.forge.baseUrl(),RepositoryEventKind.FACTORY,"TEST-delivery-"+number,activity));
    }

    void replay(String payload) throws Exception {
        consumer.on(payload);
        int size=fixture.store.history(item.workItemId()).size();
        consumer.on(payload);
        assertEquals(size,fixture.store.history(item.workItemId()).size());
    }

    void receipts(int expected,String outcome) throws Exception {
        assertEquals(expected,fixture.count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND channel='scm' AND outcome=?",
                item.workItemId(),outcome));
    }
}
