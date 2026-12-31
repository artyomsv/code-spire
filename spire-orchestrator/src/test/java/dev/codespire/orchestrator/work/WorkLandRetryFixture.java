package dev.codespire.orchestrator.work;

import io.restassured.response.ValidatableResponse;
import java.util.Map;
import static io.restassured.RestAssured.given;

abstract class WorkLandRetryFixture extends WorkContinuedLandFixture {
    /** An approved land GitHub refuses for something only a person can give. */
    String handedBlocked() throws Exception {
        String id=approved();openAt(HEAD,"blocked",null);land.drain();
        handed(id,"land_blocked");return id;
    }
    ValidatableResponse command(String id,String action,long revision,String note) {
        return given().contentType("application/json").body(Map.of("expectedRevision",revision,"note",note))
                .post("/api/work-items/"+id+"/"+action).then();
    }
    ValidatableResponse retry(String id,String note) {return command(id,"retry-land",store.history(id).size(),note);}
    ValidatableResponse stop(String id,String note) {return command(id,"stop-land",store.history(id).size(),note);}
    long effects(String id,String state) throws Exception {
        return count("SELECT count(*) FROM work_land_effect WHERE work_item_id=? AND state=?",id,state);
    }
}
