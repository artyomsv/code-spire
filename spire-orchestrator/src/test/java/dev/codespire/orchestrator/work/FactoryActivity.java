package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.*;
import dev.codespire.contract.port.RawWebhook;
import dev.codespire.contract.work.WorkExecution;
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

    record Sender(long id,String type,String login) {
        static final Sender BOT=new Sender(900456,"Bot","TEST-scanner[bot]");
        static final Sender HUMAN=new Sender(900123,"User","TEST-person");

        Sender withId(long actor) {return new Sender(actor,type,login);}
    }

    record Webhook(String event,String action,String content) {
        static final Webhook FIX=new Webhook("issue_comment","created","/fix");
        static final Webhook PRIVATE_COMMENT=new Webhook("issue_comment","created","TEST-private@example.invalid");
        static final Webhook APPROVAL=new Webhook("pull_request_review","submitted","APPROVED");
        static final Webhook MERGE=new Webhook("pull_request","closed","merged");
        static final Webhook CLOSE=new Webhook("pull_request","closed","closed");

        static Webhook push(String head) {return new Webhook("push",null,head);}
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
        Webhook hook=action==Action.PUSH ? Webhook.push(item.progress().execution().head())
                :new Webhook(action.event,action.action,EXTERNAL);
        return webhook(hook,sender,number);
    }

    String webhook(Webhook hook,Sender sender,int number) throws Exception {
        ObjectNode root=payload(hook,sender,number);
        RawWebhook raw=signed(hook.event(),fixture.mapper.writeValueAsBytes(root));
        GitHubIngress ingress=new GitHubIngress(WorkFixture.SECRET,fixture.mapper,Set.of("fix"));
        assertTrue(ingress.verifySignature(raw));
        IntegrationEvent.RepositoryActivity activity=assertInstanceOf(IntegrationEvent.RepositoryActivity.class,ingress.activity(raw).getFirst());
        assertEquals("Bot".equals(sender.type()),activity.attribution().bot());
        if("push".equals(hook.event()))assertEquals(hook.content(),activity.head());
        return fixture.mapper.writeValueAsString(new RepositoryDelivery(fixture.repository,UUID.randomUUID(),1,"github",
                fixture.forge.baseUrl(),RepositoryEventKind.FACTORY,"TEST-delivery-"+number,activity));
    }

    /** A signed delivery that GitHub sends and that holds nothing for the factory. */
    void nothingToDeliver(Webhook hook,Sender sender,int number) throws Exception {
        RawWebhook raw=signed(hook.event(),fixture.mapper.writeValueAsBytes(payload(hook,sender,number)));
        assertTrue(new GitHubIngress(WorkFixture.SECRET,fixture.mapper,Set.of("fix")).activity(raw).isEmpty());
    }

    private ObjectNode payload(Webhook hook,Sender sender,int number) {
        String event=hook.event(),action=hook.action(),content=hook.content();
        ObjectNode root=fixture.mapper.createObjectNode();
        root.putObject("sender").put("id",sender.id()).put("type",sender.type()).put("login",sender.login());
        root.putObject("repository").put("full_name",fixture.scope);
        if(action!=null)root.put("action",action);
        target(root,hook);
        if(event.endsWith("_comment"))root.putObject("comment").put("id",number).put("body",content);
        if("pull_request_review".equals(event))root.putObject("review").put("id",17).put("body",content)
                .put("state","APPROVED".equals(content)?"APPROVED":"COMMENTED");
        return root;
    }

    private void target(ObjectNode root,Webhook hook) {
        WorkExecution execution=item.progress().execution();
        long pr=execution.pullRequest().number();
        if("push".equals(hook.event())) {
            root.put("ref","refs/heads/"+item.control().branch()).put("after",hook.content());
        } else if("issue_comment".equals(hook.event())) {
            root.putObject("issue").put("number",pr).putObject("pull_request");
        } else {
            ObjectNode pull=root.putObject("pull_request").put("number",pr);
            pull.putObject("head").put("ref",item.control().branch()).put("sha",execution.head());
            if("closed".equals(hook.action()))close(pull,hook.content());
        }
    }

    private static void close(ObjectNode pull,String content) {
        boolean merged="merged".equals(content);
        pull.put("merged",merged);
        if(merged)pull.putObject("merged_by").put("id",Sender.HUMAN.id());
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
