package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@io.quarkus.test.security.TestSecurity(user="TEST-operator",roles="spire-admin")
class WorkItemProjectionTest extends WorkFixture {
    /** The title is the one ticket text a work item keeps, and only as ciphertext (artyomsv/code-spire#643, ADR-043). */
    @Test void containsNoTrackerContentColumns() throws Exception {
        intake.accept(signed("900123"));
        Map<String,String> types=new HashMap<>();
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT column_name,data_type FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='work_item'");ResultSet rs=ps.executeQuery()) {
            while(rs.next())types.put(rs.getString(1),rs.getString(2));
        }
        Set<String> columns=types.keySet();
        assertTrue(columns.containsAll(Set.of("workflow_status","profile_version","issue_id","generation")));
        Set<String> content=new HashSet<>(Set.of("title","body","status","tracker_status","ticket","payload"));
        content.retainAll(columns);
        assertEquals(Set.of("title"),content);
        assertEquals("bytea",types.get("title"),"the title is stored as ciphertext, never as text");
        assertEquals(1,count("SELECT count(*) FROM work_item WHERE id=? AND title IS NOT NULL",itemId));
        assertEquals(0,count("SELECT count(*) FROM work_item WHERE id=? AND (position('TEST-remote-title-secret'::bytea IN title)>0"
                +" OR (to_jsonb(work_item)-'title')::text LIKE '%TEST-remote-%-secret%')",itemId),"no ticket text in the clear");
        assertEquals(1,count("SELECT count(*) FROM work_item WHERE id=?",itemId));
    }
}
