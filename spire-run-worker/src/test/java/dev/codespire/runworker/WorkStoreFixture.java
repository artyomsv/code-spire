package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.*;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkStoreFixture {
    @Inject WorkRunStore store;
    @Inject HeldReleases releases;
    @Inject RunRuntime runtime;
    @Inject WorkPublicationClaims publications;
    @Inject WorkspaceLeases leases;
    @Inject HeldBuildUsers users;
    @Inject RunClaimStore claims;
    @Inject DataSource dataSource;
    @Inject com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Inject dev.codespire.encryption.EncryptionService encryption;
    final List<String> ids = new ArrayList<>();

    @AfterEach void deleteExactFixtures() throws Exception {
        try(Connection c=dataSource.getConnection()) {
            for(String id:ids) {
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.work_publication_revocation WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.work_run WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.run_claim WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
                try(PreparedStatement ps=c.prepareStatement("DELETE FROM runworker.run_lease WHERE run_id=?")){ps.setString(1,id);ps.executeUpdate();}
            }
        }
    }

    List<RunResult> pending(String id){return java.util.stream.Stream.concat(store.pendingResults().stream(), store.pendingParked().stream()).filter(r->r.runId().equals(id)).toList();}
    RunCommand.ExecuteWorkRun prepared(){var command=command();store.claim(command);store.saveUnit(command.runId(),unit(command.runId()));return command;}
    RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun command){return new RunResult.RunWorkReady(command.runId(),command.work(),"b".repeat(40),List.of("TEST-file"),Map.of("INPUT",7L),12);}
    RunCommand.PublishWorkRun permit(RunCommand.ExecuteWorkRun command,WorkRunBinding work,String head,Instant issued,Instant expiry){return new RunCommand.PublishWorkRun(command.runId(),new WorkPublicationPermit(work,UUID.randomUUID(),head,issued,expiry,List.of("TEST-protected/**")),"TEST-rotated-ciphertext");}
    RunCommand.ExecuteWorkRun command() {
        String id="TEST-work-store-"+UUID.randomUUID();ids.add(id);
        var execution=new RunCommand.ExecuteRun(id,new dev.codespire.contract.scm.RepoRef("TEST-workspace","TEST-repo"),
                "https://example.invalid/TEST/repo.git","main","a".repeat(40),"spire/TEST-build",
                "TEST-private-prompt","TEST-harness","TEST-model","TEST-agent-image",List.of(),60,"TEST-scm-ciphertext","TEST-harness-ciphertext");
        return new RunCommand.ExecuteWorkRun(execution,new WorkRunBinding("TEST-item",1,UUID.randomUUID(),"a".repeat(64)));
    }
    RunUnitSpec unit(String id) {
        var part=new ContainerSpec("TEST-image",List.of("TEST-command"),Map.of("TEST_SECRET","TEST-private-key"),List.of());
        return new RunUnitSpec(id,part,part,part,EnterpriseEnvironment.NONE, EgressPolicy.OFF,64*1024*1024,500_000_000,16*1024*1024,Duration.ofSeconds(60));
    }
}
