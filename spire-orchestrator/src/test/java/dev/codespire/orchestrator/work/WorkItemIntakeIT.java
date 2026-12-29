package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@io.quarkus.test.security.TestSecurity(user="TEST-operator",roles="spire-admin")
class WorkItemIntakeIT extends WorkSourceParityCases {
    @Override WorkSourceType type() { return WorkSourceType.GITHUB; }
    private ListPage<WorkItemResource.View> list(String limit, String status) {
        WorkItemListParams params = new WorkItemListParams();
        params.offset = "0";
        params.limit = limit;
        params.status = status;
        return resource.list(params);
    }

    @jakarta.inject.Inject WorkActivityPoller poller;
    @jakarta.inject.Inject WorkItemTransitions transitions;
    @jakarta.inject.Inject WorkSourceEffects effects;

    @Test void requestBaseline() throws Exception {
        new WorkRequestTrace(this).measure();
    }
    @Test void signedLabelCreatesOneVisibleItemAcrossRedelivery() throws Exception {
        WorkSourceDelivery delivery=signed("900123");
        assertEquals(itemId,intake.accept(delivery));assertEquals(itemId,intake.accept(delivery));
        assertEquals(1,count("SELECT count(*) FROM work_item WHERE id=?",itemId));
        assertEquals(1,count("SELECT count(*) FROM work_item_delivery WHERE work_item_id=?",itemId));
        assertEquals(1,store.history(itemId).size());assertEquals(1,count("SELECT count(*) FROM work_item_outbox WHERE work_item_id=?",itemId));
        assertEquals(itemId,resource.get(itemId).id());
        assertTrue(list("100",null).items().stream().anyMatch(item->item.id().equals(itemId)));
    }
    /** "Needs you" spans approval, input and suspension, so one filter names several statuses. */
    @Test void aFilterMayNameSeveralStatuses() throws Exception {
        intake.accept(signed("900123"));
        // A new ticket waits for the copy sweep, which the list files apart from awaiting_input (artyomsv/code-spire#613).
        String status=WorkItemListQuery.PREPARING;assertTrue(resource.get(itemId).preparing());
        var page=list("100","waiting_approval, "+status+" ,suspended");
        assertTrue(page.items().stream().anyMatch(item->item.id().equals(itemId)));
        assertTrue(page.items().stream().allMatch(item->java.util.Set.of("waiting_approval",status,"suspended").contains(item.preparing()?status:item.workflowStatus())));
        assertFalse(list("100","TEST-no-such-status").items().stream().anyMatch(item->item.id().equals(itemId)));
        assertTrue(page.counts().getOrDefault(status,0L)>=1,"counts cover every page, not just this one");
        assertThrows(jakarta.ws.rs.BadRequestException.class,()->list("100"," , "));
    }
    /** One paging rule for every list: the endpoint answers a page of 200, and a larger ask is refused rather than cut down. */
    @Test void aLimitOf200IsAnsweredAndAbove200IsRefused() {
        assertEquals(200,list("200",null).limit(),"the old 100-row ceiling is gone");
        assertThrows(jakarta.ws.rs.BadRequestException.class,()->list("201",null));
    }
    /** Without a hint nothing says who applied the label, so the delivery leaves the item as it is. */
    @Test void aDeliveryWithoutAHintWhoseAuditFailedChangesNothing() throws Exception {
        intake.accept(signed("900123"));
        forge.stubFor(get(urlEqualTo(path+"/timeline?per_page=100&page=1")).willReturn(aResponse().withStatus(503)));
        assertNull(intake.reconcile(sources.get(source).orElseThrow(),issue,null,"TEST-no-hint"));
        assertEquals(1,store.history(itemId).size());
        assertEquals("tracker_unavailable",sources.get(source).orElseThrow().health());
    }
    /** The profile is what the item used, so a label that is removed later does not take it from the screens. */
    @Test void anItemKeepsTheNameOfItsProfileAfterItsLabelIsRemoved() throws Exception {
        intake.accept(signed("900123"));
        WorkItemResource.Profile used=resource.get(itemId).profile();
        assertEquals(profile,used.id());
        com.fasterxml.jackson.databind.node.ObjectNode changed=ticket();changed.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(changed.toString())));
        intake.reconcile(sources.get(source).orElseThrow(),issue,null,"TEST-label-removed");
        assertNull(store.load(itemId).policy().selected());
        assertEquals(used,resource.get(itemId).profile());
        assertEquals(used,list("100","not_eligible").items().stream().filter(item->item.id().equals(itemId)).findFirst().orElseThrow().profile());
    }
    @Test void aRescanUsesTheSamePolicyAndDoesNotDuplicateTheItem() throws Exception {
        intake.accept(signed("900123"));
        forge.stubFor(get(urlEqualTo("/repos/"+scope+"/issues?state=open&sort=created&direction=asc&per_page=100&page=1"))
                .willReturn(okJson(mapper.createArrayNode().add(ticket()).toString())));
        assertTrue(scanner.scan(source));assertEquals(1,store.history(itemId).size());
        assertEquals(1,count("SELECT count(*) FROM work_item WHERE id=?",itemId));
        assertNull(sources.get(source).orElseThrow().cursor());
    }
    /**
     * A label stores the stable provider id, which is the only identity safe to keep. The screen has
     * to name a person, so the read carries the handles the tracker observed for this source's
     * allowed people — resolved per read, never written onto the label.
     */
    @Test void theItemCarriesTheObservedHandlesForTheIdsOnItsLabels() throws Exception {
        intake.accept(signed("900123"));
        var view=resource.get(itemId);
        assertTrue(view.appliedLabels().stream().anyMatch(label->"900123".equals(label.actorId())),"the label keeps the id");
        var person=view.people().stream().filter(row->"900123".equals(row.providerUserId())).findFirst().orElseThrow();
        assertEquals("TEST-person",person.handle());
        // Every history entry names its attempt, so an earlier attempt cannot read as proof for this one.
        assertTrue(view.events().stream().allMatch(event->event.generation()==view.generation()));
    }
    @Test void anAccountOutageCannotRetireOrDeleteTheWorkflow() throws Exception {
        intake.accept(signed("900123"));
        forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(403)));
        assertNull(intake.accept(signed("900123")));
        assertEquals("awaiting_input",resource.get(itemId).workflowStatus());
        assertEquals("tracker_unavailable",sources.get(source).orElseThrow().health());
        assertThrows(jakarta.ws.rs.ServiceUnavailableException.class,()->resource.tracker(itemId));
    }
}
