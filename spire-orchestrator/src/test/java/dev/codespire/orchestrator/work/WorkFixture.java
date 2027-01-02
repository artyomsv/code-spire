package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.event.*;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.provider.*;
import dev.codespire.orchestrator.repository.*;
import dev.codespire.worksource.*;
import dev.codespire.worksource.github.GitHubWorkIngress;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;

/** Real registries and encrypted JDBC event store on Dev Services; every row belongs to this TEST fixture. */
abstract class WorkFixture {
    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;
    @Inject ProviderRegistry providers;
    @Inject RepositoryRegistry repositories;
    @Inject WorkSourceAdministration administration;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemIntake intake;
    @Inject WorkItemStore store;
    @Inject WorkItemResource resource;
    @Inject WorkSourceScanner scanner;
    @Inject WorkItemTitles titles;
    @Inject WorkItemTransitions selections;
    WireMockServer forge;
    UUID account, repository, source, profile;
    final List<UUID> extraProfiles=new ArrayList<>();
    final List<String> extraItems=new ArrayList<>();
    final List<UUID> extraRepositories = new ArrayList<>();
    String scope, itemId, path;
    WorkIssueLocation issue;
    static final String PROBE_LIST = "/repositories/10001/issues?state=open&sort=created&direction=asc&per_page=100&page=1";
    static final String LABEL = "TEST-autonomous";
    static final String SECRET = "TEST-work-hook-secret";

    /** Change the revision without changing the selection on any fixture ticket. */
    void addUnusedMapping() {
        WorkPolicyRegistry.Policy policy = policies.get(repository);
        WorkPolicyRegistry.Pin ceiling = WorkPolicyRegistry.Pin.of(policy.ceiling());
        Map<String, WorkPolicyRegistry.Pin> mappings = new HashMap<>();
        policy.mappings().forEach((label, value) -> mappings.put(label, WorkPolicyRegistry.Pin.of(value)));
        mappings.put("TEST-unused-" + UUID.randomUUID(), ceiling);
        policies.save(repository, new WorkPolicyRegistry.Input(policy.revision(), ceiling, mappings));
        Assertions.assertEquals(policy.revision() + 1, policies.get(repository).revision());
    }

    @BeforeEach void seedWork() {
        forge = new WireMockServer(WireMockConfiguration.options().dynamicPort().http2PlainDisabled(true)); forge.start();
        forge.stubFor(get(urlEqualTo(PROBE_LIST)).willReturn(okJson("[]")));
        String slug = "TEST-" + UUID.randomUUID(); scope = "TEST-work/" + slug;
        account = UUID.fromString(providers.create(new ProviderInput("TEST-work-account-" + UUID.randomUUID(), "github", forge.baseUrl(),
                "bearer", null, "TEST-work-token", "TEST-bot", true, List.of(), "TEST-bot", null, "FACTORY")).id());
        repository = repositories.create(new RepositoryInput("github", forge.baseUrl(), "TEST-work", slug, true, null, account)).id();
        forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(okJson(mapper.createObjectNode().put("id", 10001)
                .put("full_name", scope).put("html_url", forge.baseUrl() + "/" + scope).toString())));
        source = administration.create(new WorkSourceAdministration.Input("TEST-source-" + UUID.randomUUID(), WorkSourceType.GITHUB,
                forge.baseUrl(), scope, repository, account, true)).id();
        forge.stubFor(get(urlEqualTo("/users/TEST-person")).willReturn(okJson("{\"id\":900123,\"login\":\"TEST-person\"}")));
        forge.stubFor(get(urlEqualTo("/user/900123")).willReturn(okJson("{\"id\":900123,\"login\":\"TEST-person\"}")));
        administration.saveActor(source, new WorkSourceAdministration.ActorInput("TEST-person", "900123", 1));
        profile = UUID.randomUUID();
        EnumMap<WorkPolicy.Phase,String> modes = new EnumMap<>(WorkPolicy.Phase.class);
        for (WorkPolicy.Phase phase : WorkPolicy.Phase.values()) modes.put(phase, switch (phase) {
            case DELIVER -> "pr"; case LAND -> "auto_if_green"; default -> "auto";
        });
        policies.createVersion(new WorkPolicy.Profile(profile, "TEST-profile-" + profile, 1, Math.abs(profile.hashCode() % 1000000000), modes));
        WorkPolicyRegistry.Pin pin = new WorkPolicyRegistry.Pin(profile,1);
        policies.save(repository, new WorkPolicyRegistry.Input(0,pin,Map.of(LABEL,pin)));
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,forge.baseUrl(),"10001","50001"), "42",
                URI.create(forge.baseUrl()+"/"+scope+"/issues/42"));
        itemId = WorkItemIds.of(ScmType.GITHUB, forge.baseUrl(), sources.get(source).orElseThrow().repository(), issue.ref());
        path = "/repos/"+scope+"/issues/42";
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        audit("900123");
    }

    ObjectNode ticket() {
        ObjectNode ticket = mapper.createObjectNode().put("id",50001).put("number",42).put("repository_url",forge.baseUrl()+"/repos/"+scope)
                .put("html_url",issue.link().toString()).put("title","TEST-remote-title-secret").put("body","TEST-remote-body-secret")
                .put("state","open").put("updated_at","2026-09-13T12:00:00Z");
        ticket.putArray("labels").addObject().put("name",LABEL); return ticket;
    }
    void audit(String actor) {
        ObjectNode event = mapper.createObjectNode().put("id",101).put("event","labeled").put("created_at","2026-09-13T12:00:00Z");
        event.putObject("label").put("name",LABEL);
        if (actor == null) event.putNull("actor"); else event.putObject("actor").put("id",Long.parseLong(actor));
        forge.stubFor(get(urlEqualTo(path+"/timeline?per_page=100&page=1")).willReturn(okJson(mapper.createArrayNode().add(event).toString())));
    }
    WorkSourceDelivery signed(String actor) throws Exception {
        return signed(actor, ticket());
    }
    WorkSourceDelivery signed(String actor, ObjectNode delivered) throws Exception {
        return signed(actor, delivered, "labeled");
    }
    WorkSourceDelivery signed(String actor, String action) throws Exception {
        return signed(actor, ticket(), action);
    }
    WorkSourceDelivery signed(String actor, ObjectNode delivered, String action) throws Exception {
        ObjectNode root = mapper.createObjectNode().put("action",action); root.set("issue",delivered);
        root.putObject("repository").put("id",10001).put("full_name",scope);
        if (Set.of("labeled", "unlabeled").contains(action)) root.putObject("label").put("name",LABEL);
        if (actor != null) root.putObject("sender").put("id",Long.parseLong(actor));
        byte[] body = mapper.writeValueAsBytes(root);
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        List<WorkSourceSignal> signals = new GitHubWorkIngress(SECRET,mapper).translate(Map.of("X-GitHub-Event","issues",
                "X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(body))),body,forge.baseUrl());
        return new WorkSourceDelivery(repository,source,UUID.randomUUID(),1,"github",forge.baseUrl(),sources.get(source).orElseThrow().repository(),
                HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body)), signals.getFirst());
    }
    void allowAnotherActor() {
        String person = "{\"id\":900456,\"login\":\"TEST-other\"}";
        forge.stubFor(get(urlEqualTo("/users/TEST-other")).willReturn(okJson(person)));
        forge.stubFor(get(urlEqualTo("/user/900456")).willReturn(okJson(person)));
        administration.saveActor(source, new WorkSourceAdministration.ActorInput("TEST-other", "900456",
                sources.get(source).orElseThrow().version().source()));
    }

    long count(String sql, Object... values) throws SQLException {
        try (Connection c=dataSource.getConnection(); PreparedStatement ps=c.prepareStatement(sql)) {
            for(int index=0;index<values.length;index++)ps.setObject(index+1,values[index]);
            try(ResultSet rs=ps.executeQuery()){rs.next();return rs.getLong(1);}
        }
    }
    /** Any number of bound values, including none. The single-value form below predates it. */
    /**
     * For a test that names its workers and their partitions. What other tests left open can have a partition of its own, 0 for
     * example, and would count for the worker of this test that reads it. Here it is in the list of a worker that takes no more
     * work, so it takes no slot. Call it before the test makes rows: those count as always.
     */
    void theRestIsElsewhere() throws SQLException {
        executeWith("DELETE FROM run_worker");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES ('TEST-rest','DOCKER',0,1,now(),'{}')");
        executeWith("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) SELECT 'TEST-rest',run_id,true,now() FROM factory_run"
                + " UNION SELECT 'TEST-rest',attempt_id::text,true,now() FROM work_verify_effect");
    }
    void executeWith(String sql,Object... values) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(sql)) {
            for(int index=0;index<values.length;index++)ps.setObject(index+1,values[index]);
            ps.executeUpdate();
        }
    }

    /** Another item row on this fixture's source, copied from {@code template}; {@link #cleanWork} removes it. */
    String copyItem(String template) throws SQLException {
        String copy="TEST-extra-"+UUID.randomUUID();
        extraItems.add(copy);
        executeWith("""
                INSERT INTO work_item(id,source_id,repository_id,issue_id,issue_key,tracker_url,generation,policy_revision,phase,workflow_status,reason,revision,updated_at)
                SELECT ?,source_id,repository_id,?,'TEST-1',tracker_url,1,policy_revision,phase,workflow_status,reason,1,now() FROM work_item WHERE id=?""",
                copy,"TEST-issue-"+copy,template);
        return copy;
    }

    /** Makes the next pass of this source list every open ticket, as the one every six hours does. */
    void expectFullPass() throws SQLException {
        execute("UPDATE work_source SET scan_full_at=NULL WHERE id=?",source);
    }

    /** The item a version before artyomsv/code-spire#638 made for a ticket that never had a factory label. */
    String legacyIdle(WorkIssueLocation ticket) {
        WorkSourceRegistry.Source registered=sources.get(source).orElseThrow();
        WorkPolicyRegistry.Policy policy=policies.get(repository);
        String id=WorkItemIds.of(registered.scm(),registered.forgeOrigin(),registered.repository(),ticket.ref());
        WorkPolicy.Selection nothing=selections.select(registered,policy,new WorkEvidence(ticket,List.of(),null),null);
        WorkItemEvent observed=WorkItemLifecycle.reconcile(id,source,repository,ticket,policy.revision(),
                WorkItemTransitions.authority(registered),nothing,null)
                .controlled(new WorkControl(null,null,null,null,null,null,null,null,"TEST-bot"));
        QuarkusTransaction.requiringNew().run(()->{
            try(Connection c=dataSource.getConnection()) {store.appendDecision(c,List.of(),observed,"TEST-legacy-scan");}
            catch(Exception failure) {throw new IllegalStateException(failure);}
        });
        Assertions.assertEquals("not_eligible",store.load(id).workflowStatus());
        return id;
    }

    void execute(String sql,Object value) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(sql)){ps.setObject(1,value);ps.executeUpdate();}
    }
    @AfterEach void cleanWork() throws Exception {
        try {
            Set<String> cleanup=new HashSet<>(extraItems);if(itemId!=null)cleanup.add(itemId);
            for(String owned:cleanup)cleanItem(owned);
            for(UUID extra:extraRepositories)cleanRepository(extra);
            if(repository!=null)cleanRepository(repository);
            if(profile!=null)cleanProfile(profile);
            for(UUID extra:extraProfiles)cleanProfile(extra);
            if(account!=null)execute("DELETE FROM scm_provider WHERE id=?",account);
        } finally { if(forge!=null)forge.stop(); }
    }

    /** An item's rows, the ones that reference it first. */
    private void cleanItem(String owned) throws SQLException {
        execute("DELETE FROM work_activity_receipt WHERE work_item_id=?",owned);
        execute("DELETE FROM work_run_hold_outbox WHERE work_item_id=?",owned);
        execute("DELETE FROM work_land_effect WHERE work_item_id=?",owned);
        execute("DELETE FROM work_review_fix WHERE work_item_id=?",owned);
        execute("DELETE FROM work_check_log_notice WHERE work_item_id=?",owned);
        execute("DELETE FROM work_land_observation WHERE work_item_id=?",owned);
        execute("DELETE FROM work_verify_effect WHERE work_item_id=?",owned);
        execute("DELETE FROM work_prepare_effect WHERE work_item_id=?",owned);
        execute("DELETE FROM work_step_summary WHERE work_item_id=?",owned);
        execute("DELETE FROM work_delivery_effect WHERE work_item_id=?",owned);
        execute("DELETE FROM work_run_effect WHERE work_item_id=?",owned);
        execute("DELETE FROM llm_charge WHERE subject_kind='RUN' AND subject_id IN (SELECT run_id FROM factory_run WHERE work_item_id=?)",owned);
        execute("DELETE FROM factory_run WHERE work_item_id=?",owned);
        execute("DELETE FROM work_tracker_outbox WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item_gate WHERE work_item_id=?",owned);
        execute("DELETE FROM work_phase_attempt WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item_outbox WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item_preparation_attempt WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item_artifact WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item_delivery WHERE work_item_id=?",owned);
        execute("DELETE FROM work_item WHERE id=?",owned);
        execute("DELETE FROM event_log WHERE stream_id=?",owned);
    }

    /** A repository's rows, the ones that reference it first; its items are gone by now. */
    private void cleanRepository(UUID owned) throws SQLException {
        execute("DELETE FROM work_source_actor WHERE source_id IN (SELECT id FROM work_source WHERE repository_id=?)",owned);
        execute("DELETE FROM work_source WHERE repository_id=?",owned);
        execute("DELETE FROM work_label_mapping WHERE repository_id=?",owned);
        execute("DELETE FROM work_repository_policy WHERE repository_id=?",owned);
        execute("DELETE FROM repository_build_defaults WHERE repository_id=?",owned);
        execute("DELETE FROM repository_land_settings WHERE repository_id=?",owned);
        execute("DELETE FROM repository_account WHERE repository_id=?",owned);
        execute("DELETE FROM repository WHERE id=?",owned);
    }

    private void cleanProfile(UUID owned) throws SQLException {
        execute("DELETE FROM autonomy_profile_version WHERE profile_id=?",owned);
        execute("DELETE FROM autonomy_profile WHERE id=?",owned);
    }
}
