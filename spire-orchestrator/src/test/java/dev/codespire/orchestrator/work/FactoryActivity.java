package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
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

    enum Sender {
        BOT(900456,"Bot","TEST-scanner[bot]"),
        HUMAN(900123,"User","TEST-person");

        final long id;
        final String type,login;
        Sender(long id,String type,String login) {this.id=id;this.type=type;this.login=login;}
    }
    static final String EXTERNAL="TEST external scanning finding";

    private final WorkFixture fixture;
    private final WorkActivityConsumer consumer;
    private final WorkItemEvent item;

    FactoryActivity(WorkFixture fixture,WorkActivityConsumer consumer,String id) {
        this.fixture=fixture;
        this.consumer=consumer;
        item=fixture.store.load(id);
    }

    String delivery(Action action,Sender sender,int number) throws Exception {
        return webhook(action.event,action.action,sender.id,sender,number,EXTERNAL);
    }

    String webhook(String event,String action,long actor,Sender sender,int number,String content) throws Exception {
        return encode(payload(event,action,number,content),event,actor,sender,number);
    }

    String botPush(String head,int number) throws Exception {
        var root=payload("push",null,number,"").put("after",head);
        return encode(root,"push",Sender.BOT.id,Sender.BOT,number);
    }

    private String encode(ObjectNode root,String event,long actor,Sender sender,int number) throws Exception {
        var mapper=fixture.mapper;
        root.putObject("sender").put("id",actor).put("type",sender.type).put("login",sender.login);
        var raw=signed(event,mapper.writeValueAsBytes(root));
        var ingress=new GitHubIngress(WorkFixture.SECRET,mapper,Set.of("fix"));
        assertTrue(ingress.verifySignature(raw));
        var activity=assertInstanceOf(IntegrationEvent.RepositoryActivity.class,ingress.activity(raw).getFirst());
        assertEquals(sender==Sender.BOT,activity.attribution().bot());
        return mapper.writeValueAsString(new RepositoryDelivery(fixture.repository,UUID.randomUUID(),1,"github",
                fixture.forge.baseUrl(),RepositoryEventKind.FACTORY,"TEST-delivery-"+number,activity));
    }

    private ObjectNode payload(String event,String action,int number,String content) {
        var root=fixture.mapper.createObjectNode();
        root.putObject("repository").put("full_name",fixture.scope);
        if(action!=null)root.put("action",action);
        target(root,event,action,content);
        if(event.endsWith("_comment"))root.putObject("comment").put("id",number).put("body",content);
        if("pull_request_review".equals(event))root.putObject("review").put("id",17).put("body",content)
                .put("state","APPROVED".equals(content)?"APPROVED":"COMMENTED");
        return root;
    }

    private void target(ObjectNode root,String event,String action,String content) {
        var execution=item.progress().execution();
        long pr=execution.pullRequest().number();
        if("push".equals(event)) {
            root.put("ref","refs/heads/"+item.control().branch()).put("after",execution.head());
        } else if("issue_comment".equals(event)) {
            root.putObject("issue").put("number",pr).putObject("pull_request");
        } else {
            var pull=root.putObject("pull_request").put("number",pr);
            pull.putObject("head").put("ref",item.control().branch()).put("sha",execution.head());
            if("closed".equals(action))close(pull,content);
        }
    }

    private static void close(ObjectNode pull,String content) {
        boolean merged="merged".equals(content);
        pull.put("merged",merged);
        if(merged)pull.putObject("merged_by").put("id",Sender.HUMAN.id);
    }

    private static RawWebhook signed(String event,byte[] body) throws Exception {
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WorkFixture.SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return new RawWebhook(Map.of("X-GitHub-Event",event,
                "X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(body))),body);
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
