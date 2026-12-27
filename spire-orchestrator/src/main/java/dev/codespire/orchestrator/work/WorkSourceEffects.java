package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.LandSettings;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/**
 * One durable write claim. Uncertain outcomes are inspected, never blindly sent a second time. Only a write that is
 * proved never sent ({@link WorkSourceException#nothingWritten}) is tried again.
 *
 * <p>Four classes of row (M4 land, spec §7.7, A1). A {@code phase} row is bound to the revision and phase that
 * enqueued it and to that phase's current policy mode. A {@code post_land} row is the ticket after land: enqueued
 * with WORK_ITEM_LANDED and sent whatever the item's phase or status afterwards, checked against the repository's
 * ticket rule instead of a phase mode. A {@code draft} row (M4 slice 3) is a written specification or plan on the
 * ticket: bound to the generation and the draft attempt, sent like a post-land comment whatever the item does next, and
 * refused by a takeover or a new generation. A {@code reply} row tells a person why their command did nothing: sent as a
 * draft row is, and kept through a takeover. It is sent only while everyone who reads the ticket can read the comment
 * it answers, which the tracker says just before the write ({@link WorkSource#reply}).
 */
@ApplicationScoped
public class WorkSourceEffects {
    private static final org.jboss.logging.Logger LOG=org.jboss.logging.Logger.getLogger(WorkSourceEffects.class);
    static final String PHASE="phase", POST_LAND="post_land", DRAFT="draft", REPLY="reply";
    /** The reason of a reply that will never be sent, because not everyone may read the comment it answers. */
    static final String COMMENT_NOT_OPEN="comment_not_open";
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemTransitions transitions;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject LandSettings landSettings;
    @Inject WorkClock clock;
    public enum Kind { COMMENT, TRANSITION }
    /** @param invitation what a comment ends with only while its decision is still open; null for none and in older rows */
    public record Intent(Kind kind, String value, WorkInvitation invitation) {
        public Intent(Kind kind, String value) { this(kind,value,null); }
    }
    /** A phase decision's row: its identity, and the item at the revision that decided it. */
    record PhaseRow(UUID id, String itemId, long revision, Intent intent) {}
    public record Status(UUID id, String state, String remoteId, String reason) {}
    private record Pending(UUID id, String item, long generation, long revision, String phase, Intent intent, String state, String effectClass, String answers) {}
    /** A post-land row: the landed item, the revision WORK_ITEM_LANDED holds, and what to send. */
    record PostLand(WorkItemEvent landed, long revision, Intent intent) {}
    /** The item an effect writes to and the source whose tracker it is written through. */
    private record Ticket(WorkItemEvent item, WorkSourceRegistry.Source source) {}
    /** Checks the item under its row lock before the claim commits; false leaves the row unclaimed. */
    private interface Claim { boolean holds(Connection c) throws SQLException; }

    /** Called by a phase decision's transaction; it is not an HTTP permission bypass. */
    @Transactional
    public void enqueue(UUID id, String itemId, long revision, Kind kind, String value) { enqueue(new PhaseRow(id,itemId,revision,new Intent(kind,value))); }

    @Transactional
    void enqueue(PhaseRow row) {
        UUID id=row.id(); String itemId=row.itemId(); long revision=row.revision(); Intent intent=row.intent();
        if (id == null || intent.kind() == null || intent.value() == null || intent.value().isBlank()) throw new IllegalArgumentException("A tracker effect identity and value are required");
        WorkItemEvent item = store.load(itemId);
        if (item == null) throw new IllegalArgumentException("The work item does not exist");
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_tracker_outbox(effect_id,work_item_id,generation,item_revision,phase,payload)
                SELECT ?,id,generation,revision,phase,? FROM work_item WHERE id=? AND revision=?
                ON CONFLICT(effect_id) DO NOTHING
                """)) {
            ps.setObject(1,id); ps.setBytes(2,encode(id,intent));
            ps.setString(3,itemId); ps.setLong(4,revision);
            if (ps.executeUpdate() == 0) {
                Pending existing = load(id);
                if (existing == null || !existing.item().equals(itemId) || existing.revision() != revision || !existing.intent().equals(intent))
                    throw new IllegalArgumentException("Effect identity or work-item revision changed");
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /**
     * The ticket after land, on the caller's connection: inside the transaction that appends WORK_ITEM_LANDED and
     * after it, so the projection row already holds that revision. Ids are {@link #postLandId derived}, so a replayed
     * landing finds its row instead of adding one.
     */
    void enqueuePostLand(Connection c, PostLand row) throws SQLException {
        Intent intent = row.intent();
        if (intent == null || intent.kind() == null || intent.value() == null || intent.value().isBlank()) throw new IllegalArgumentException("A post-land effect identity and value are required");
        String itemId = row.landed().workItemId();
        long revision = row.revision();
        UUID id = postLandId(itemId, row.landed().generation(), intent.kind());
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_tracker_outbox(effect_id,work_item_id,generation,item_revision,phase,payload,effect_class)
                SELECT ?,id,generation,revision,phase,?,'post_land' FROM work_item WHERE id=? AND revision=?
                ON CONFLICT(effect_id) DO NOTHING
                """)) {
            ps.setObject(1,id); ps.setBytes(2,encode(id,intent)); ps.setString(3,itemId); ps.setLong(4,revision);
            if (ps.executeUpdate() == 1) return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_tracker_outbox WHERE effect_id=? AND work_item_id=? AND effect_class='post_land'")) {
            ps.setObject(1,id); ps.setString(2,itemId);
            try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new IllegalStateException("Work item "+itemId+" is not at revision "+revision+"; the post-land effect was not enqueued"); }
        }
    }

    /** One comment per draft attempt. */
    static UUID draftId(UUID attempt) {
        return UUID.nameUUIDFromBytes(("draft-comment:"+attempt).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** One post-land row per item, generation and kind: a landing is recorded once per generation (spec §7.9). */
    static UUID postLandId(String itemId, long generation, Kind kind) {
        return UUID.nameUUIDFromBytes(("post-land:"+itemId+":"+generation+":"+kind).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** The transition that closes a ticket of this source type; the per-type words live in the composition root. */
    static Optional<String> closeTransition(WorkSourceType type) {
        return dev.codespire.orchestrator.provider.ProviderClients.closeTransition(type);
    }

    @Scheduled(every="${spire.work-effects-interval:2s}", concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void sweep() {
        List<UUID> ids = new ArrayList<>();
        try (Connection c=dataSource.getConnection(); PreparedStatement ps=c.prepareStatement("SELECT effect_id FROM work_tracker_outbox WHERE state IN ('pending','uncertain') AND (checked_at IS NULL OR checked_at < now()-interval '10 seconds') ORDER BY created_at LIMIT 10"); ResultSet rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getObject(1,UUID.class));
        } catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(UUID id:ids) {
            try { dispatch(id); }
            catch(RuntimeException failure) {
                // One row the outbox cannot handle must not hold back the rows behind it (A1). It stays as it was and
                // is tried again after the recheck interval. The message may quote a remote body, so only the type is logged.
                LOG.warnf("Tracker effect %s could not be dispatched (%s); it is tried again later",id,failure.getClass().getSimpleName());
                touch(id);
            }
        }
    }

    public boolean dispatch(UUID id) {
        Pending effect=load(id);
        if(effect==null || !Set.of("pending","uncertain").contains(effect.state()))return false;
        WorkItemEvent item=store.load(effect.item());
        if(item==null)return false;
        WorkSourceRegistry.Source source=sources.get(item.sourceId()).orElseThrow();
        if(!source.enabled()) { mark(id,effect.state(),effect.state().equals("pending")?"refused":"uncertain",null,"source_unavailable");return false; }
        if(effect.state().equals("uncertain")) return recover(effect,item,source);
        // A draft comment or a reply is sent as a post-land comment is: only the generation must still match.
        if(Set.of(POST_LAND,DRAFT,REPLY).contains(effect.effectClass())) return dispatchPostLand(effect,item,source);
        Optional<WorkPolicy.Phase> phase=phase(item.phase());
        // A phase row on an item past its phases (complete) has no mode to check; it is refused, never thrown on every pass.
        if(phase.isEmpty() || phase(effect.phase()).isEmpty()) { mark(id,"pending","refused",null,"unknown_phase");return false; }

        WorkPolicyRegistry.Policy policy=policies.get(source.repositoryId());
        WorkEvidence evidence=WorkEvidence.collect(()->sources.client(source),item.issue(),null);
        WorkItemTransitions.Observation observed=new WorkItemTransitions.Observation(source,policy,evidence);
        WorkPolicy.Selection selection=transitions.select(observed,item);
        String mode=selection.effective().get(phase.orElseThrow());
        if(evidence.failure()!=null || selection.selected()==null || mode==null || mode.equals("off")
                || effect.intent().kind()==Kind.TRANSITION && (!mode.equals("auto") || !item.workflowStatus().equals("active"))) {
            mark(id,"pending","refused",null,"current_policy_refused");return false;
        }
        return send(effect,new Ticket(item,source),c-> {
            if(!transitions.current(c,observed))return false;
            try(PreparedStatement ps=c.prepareStatement("SELECT generation,revision,phase FROM work_item WHERE id=? FOR UPDATE")) {
                ps.setString(1,effect.item());try(ResultSet rs=ps.executeQuery()) {
                    if(!rs.next() || rs.getLong(1)!=effect.generation() || rs.getLong(2)!=effect.revision() || !rs.getString(3).equals(effect.phase())) {
                        mark(id,"pending","refused",null,"work_item_changed");return false;
                    }
                }
            }
            return true;
        });
    }

    /**
     * The ticket after land (A1): no policy or phase mode, and whatever the item's phase now, since it is complete by
     * then. Only the generation must still match. A close is sent while the current ticket rule is still close, and
     * only once the comment that says why is sent; a refused or missing comment refuses it {@code comment_not_sent}.
     * The rule is read again inside the claim, under the locks a settings save takes (security review of the branch):
     * a save after the first read would otherwise still be overridden by a close.
     */
    private boolean dispatchPostLand(Pending effect,WorkItemEvent item,WorkSourceRegistry.Source source) {
        if(item.generation()!=effect.generation()) { mark(effect.id(),"pending","refused",null,"work_item_changed");return false; }
        if(effect.intent().kind()==Kind.TRANSITION) {
            if(landSettings.get(source.repositoryId()).ticketRule()!=LandSettings.TicketRule.CLOSE) {
                mark(effect.id(),"pending","refused",null,"ticket_rule_changed");return false;
            }
            Status comment=status(postLandId(effect.item(),effect.generation(),Kind.COMMENT));
            // A comment that will never be sent ends the close too; one still in flight defers it like any other row.
            if(comment==null || "refused".equals(comment.state())) { mark(effect.id(),"pending","refused",null,"comment_not_sent");return false; }
            if(!"sent".equals(comment.state())) { touch(effect.id());return false; }
        }
        return send(effect,new Ticket(item,source),c-> {
            if(effect.intent().kind()==Kind.TRANSITION && landSettings.lockForUpdate(c,source.repositoryId()).ticketRule()!=LandSettings.TicketRule.CLOSE) {
                mark(effect.id(),"pending","refused",null,"ticket_rule_changed");return false;
            }
            try(PreparedStatement ps=c.prepareStatement("SELECT generation FROM work_item WHERE id=? FOR UPDATE")) {
                ps.setString(1,effect.item());try(ResultSet rs=ps.executeQuery()) {
                    if(!rs.next() || rs.getLong(1)!=effect.generation()) { mark(effect.id(),"pending","refused",null,"work_item_changed");return false; }
                }
            }
            return true;
        });
    }

    private boolean send(Pending effect,Ticket ticket,Claim claim) {
        UUID id=effect.id();
        boolean reply=effect.effectClass().equals(REPLY);
        if(reply && effect.answers()==null) { mark(id,"pending","refused",null,COMMENT_NOT_OPEN);return false; }
        // Building a client can read the tracker. A failure here wrote nothing, so the row stays pending and the sweep tries it again.
        WorkSource client=WorkEffectAttempt.bounded(()->sources.client(ticket.source()));
        boolean comment=effect.intent().kind()==Kind.COMMENT;
        if(comment && !client.capabilities().contains(WorkSource.Capability.COMMENT)) { mark(id,"pending","refused",null,"comment_unsupported");return false; }
        String value=QuarkusTransaction.requiringNew().call(()-> {
            try(Connection c=dataSource.getConnection()) {
                if(!claim.holds(c))return null;
                String settled=settle(c,effect);
                // Commit uncertainty BEFORE the HTTP call: a killed process cannot later resend it.
                return mark(id,"pending","uncertain",null,"write_outcome_unknown")?settled:null;
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        });
        if(value==null)return false;
        try {
            String remote=WorkEffectAttempt.bounded(()-> {
                if(reply)return client.reply(ticket.item().issue(),new WorkSource.Reply(effect.answers(),value,id.toString()));
                if(comment)return client.comment(ticket.item().issue(),value,id.toString());
                client.transition(ticket.item().issue(),value,id.toString());return "transition-confirmed";
            });
            if(reply && remote==null) { mark(id,"uncertain","refused",null,COMMENT_NOT_OPEN);return false; }
            return mark(id,"uncertain","sent",remote,null);
        }catch(RuntimeException failure) {
            if(failure instanceof WorkSourceException known && known.nothingWritten())
                WorkEffectAttempt.release(dataSource,store,new WorkEffectAttempt.Unsent(id,effect.item(),effect.effectClass().equals(DRAFT),encode(id,effect.intent())));
            else mark(id,"uncertain","uncertain",null,"write_outcome_unknown");
            return false;
        }
    }

    /** The words to send, decided and stored inside the claim, so a recovery looks for exactly the words that were sent. */
    private String settle(Connection c,Pending effect) throws SQLException {
        WorkInvitation invitation=effect.intent().invitation();
        if(invitation==null)return effect.intent().value();
        String text=effect.intent().value()+(invitation.stands(c,effect.item(),clock.now())?invitation.text():"");
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_tracker_outbox SET payload=? WHERE effect_id=? AND state='pending'")) {
            ps.setBytes(1,encode(effect.id(),new Intent(effect.intent().kind(),text)));ps.setObject(2,effect.id());ps.executeUpdate();
        }
        return text;
    }

    private boolean recover(Pending effect,WorkItemEvent item,WorkSourceRegistry.Source source) {
        try {
            String found=WorkEffectAttempt.bounded(()-> {
                WorkSource client=sources.client(source);
                if(effect.intent().kind()==Kind.COMMENT)return client.findComment(item.issue(),effect.intent().value(),effect.id().toString());
                return client.transitionApplied(item.issue(),effect.intent().value(),effect.id().toString())?"transition-confirmed":null;
            });
            if(found!=null)return mark(effect.id(),"uncertain","sent",found,null);
        }catch(RuntimeException unavailable){ /* Preserve uncertainty; absence is not proof a timed-out write failed. */ }
        mark(effect.id(),"uncertain","uncertain",null,"write_outcome_unknown");return false;
    }
    public Status status(UUID id) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT state,remote_id,reason FROM work_tracker_outbox WHERE effect_id=?")) {
            ps.setObject(1,id);try(ResultSet rs=ps.executeQuery()){return rs.next()?new Status(id,rs.getString(1),rs.getString(2),rs.getString(3)):null;}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** The policy phase a stored name stands for; empty for a name that is none, such as complete. */
    private static Optional<WorkPolicy.Phase> phase(String name) {
        return Arrays.stream(WorkPolicy.Phase.values()).filter(phase->phase.name().equalsIgnoreCase(name)).findFirst();
    }
    private Pending load(UUID id) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT work_item_id,generation,item_revision,phase,payload,state,effect_class,reply_comment_id FROM work_tracker_outbox WHERE effect_id=?")) {
            ps.setObject(1,id);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next())return null;
                return new Pending(id,rs.getString(1),rs.getLong(2),rs.getLong(3),rs.getString(4),mapper.readValue(encryption.decrypt(rs.getBytes(5),aad(id)),Intent.class),rs.getString(6),rs.getString(7),rs.getString(8));
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException invalid){throw new IllegalStateException("Cannot decode tracker effect",invalid);}
    }
    private boolean mark(UUID id,String expected,String state,String remote,String reason) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_tracker_outbox SET state=?,remote_id=?,reason=?,checked_at=now() WHERE effect_id=? AND state=?")) {
            ps.setString(1,state);ps.setString(2,remote);ps.setString(3,reason);ps.setObject(4,id);ps.setString(5,expected);return ps.executeUpdate()==1;
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** Defers a row that failed, so it waits out the recheck interval instead of leading every batch. */
    private void touch(UUID id) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_tracker_outbox SET checked_at=now() WHERE effect_id=?")) {
            ps.setObject(1,id);ps.executeUpdate();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    byte[] encode(UUID id,Intent intent) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(intent),aad(id)); }
        catch(java.io.IOException invalid){throw new IllegalStateException("Cannot encode tracker effect",invalid);}
    }
    private static String aad(UUID id){return "work-tracker-effect:"+id;}
}
