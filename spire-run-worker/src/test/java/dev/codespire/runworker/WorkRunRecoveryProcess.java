package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.*;
import dev.codespire.runtime.docker.DockerRunRuntime;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.postgresql.ds.PGSimpleDataSource;
import java.lang.reflect.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Real worker instances in killable JVMs. Only the harness and broker are TEST boundaries. */
public final class WorkRunRecoveryProcess {
    public static void main(String[] args) throws Exception {
        ObjectMapper mapper=new ObjectMapper().registerModule(new JavaTimeModule());
        var input=mapper.readTree(System.in);String mode=input.path("mode").asText();Path directory=Path.of(args[0]);
        var command=mapper.treeToValue(input.path("command"),RunCommand.ExecuteWorkRun.class);
        String id=command.runId();if(!id.contains("TEST-"))throw new IllegalArgumentException("Only a TEST run may enter recovery proof");
        PGSimpleDataSource source=new PGSimpleDataSource();source.setUrl(input.path("url").asText());
        source.setUser(input.path("username").asText());source.setPassword(input.path("password").asText());
        var encryption=new EncryptionService(input.path("keyset").asText());
        Stores stores=Stores.on(source,mapper,encryption);
        WorkRunStore store=stores.runs();WorkspaceLeases leases=stores.leases();RunClaimStore claims=stores.claims();
        Credentials credentials=new Credentials();credentials.mapper=mapper;credentials.encryption=encryption;
        var environment=new EnterpriseEnvironmentConfig(){
            @Override public EnterpriseEnvironment environment(){return EnterpriseEnvironment.NONE;}
            @Override public List<dev.codespire.secrets.SecretScrub.Credential> proxyCredentials(){return List.of();}
        };
        RunUnitBuilder builder=new RunUnitBuilder();builder.credentials=credentials;builder.enterprise=environment;
        builder.publisherImage="spire-publisher:latest";builder.maxWallClockSeconds=60;builder.egressMode=dev.codespire.runtime.EgressPolicy.Mode.OFF;
        RunFailures failures=new RunFailures();failures.credentials=credentials;failures.enterprise=environment;
        AtomicInteger builds=new AtomicInteger();HarnessAdapter harness=WorkItemRunFixture.testHarness(builds);
        DockerRunRuntime docker=new DockerRunRuntime();builder.runtime=docker;
        // Restrict discovery to this exact fixture so a TEST watchdog cannot inspect unrelated units.
        PublicationRuntime runtime=(PublicationRuntime)Proxy.newProxyInstance(WorkRunRecoveryProcess.class.getClassLoader(),
                new Class<?>[]{PublicationRuntime.class},(proxy,method,arguments)->{
                    if(method.getName().equals("discoverUnits"))return docker.discoverUnits().stream().filter(unit->unit.runId().equals(id)).toList();
                    // Forwarding the default method to Docker would bypass this proxy for its inner cancel call.
                    if(method.getName().equals("cancelRequested") && mode.equals("hold")) {
                        write(mapper,directory,"revoked.json",Map.of("revoked",store.revoked(command),"cancelClaim",claims.taken(id,RunDispatcher.CANCEL_SLOT)));
                        new CountDownLatch(1).await(); // Kill after the revocation commit, before Docker sees stop.
                    }
                    if(method.getName().equals("publishHeld") && mode.equals("claim")) {
                        write(mapper,directory,"publishing.json",Map.of("state",store.find(id).orElseThrow().state(),"builds",builds.get()));
                        new CountDownLatch(1).await(); // Parent kills this JVM after the durable permit claim, before publisher IO.
                    }
                    try{
                        Object result=method.invoke(docker,arguments);
                        if(method.getName().equals("publishHeld") && mode.equals("observe")) {
                            write(mapper,directory,"publishing.json",Map.of("state",store.find(id).orElseThrow().state(),"builds",builds.get()));
                            new CountDownLatch(1).await(); // Push returned, but terminal evidence has not reached the store.
                        }
                        return result;
                    }catch(InvocationTargetException failure){throw failure.getCause();}
                });
        store.host=TestHosts.of(runtime,TestHosts.APPLICATION); // a row names the host that holds its unit
        List<RunResult> reports=new ArrayList<>();
        RunResultReporter reporter=new RunResultReporter(){@Override public boolean report(RunResult result){reports.add(result);return !mode.equals("build");}@Override public void post(RunResult result){report(result);}};
        RunLauncher launcher=new RunLauncher();launcher.runtime=runtime;launcher.builder=builder;launcher.failures=failures;
        launcher.harnesses=new HarnessRegistry(){@Override public HarnessAdapter forName(String name){return harness;}};
        WorkRunWorker worker=worker(stores,runtime);
        HeldUnitSuccessors successors=new HeldUnitSuccessors();successors.credentials=credentials;successors.enterprise=environment;successors.publisherImage=builder.publisherImage;successors.maxWallClockSeconds=builder.maxWallClockSeconds;successors.reads=new FakeStoredReads();worker.reads=successors.reads;
        worker.launcher=launcher;worker.successors=successors;worker.failures=failures;worker.results=reporter;
        if(mode.equals("build")) {
            worker.execute(Message.of((RunCommand)command),command).toCompletableFuture().join();
            var held=store.find(id).orElseThrow();
            write(mapper,directory,"ready.json",Map.of("ready",Objects.requireNonNull(held.ready()),"builds",builds.get(),"owner",leases.ownerId()));
            new CountDownLatch(1).await(); // Parent measures the held remote before killing this owner.
        } else {
            OrphanWatchdog watchdog=new OrphanWatchdog();watchdog.runtime=runtime;watchdog.leases=leases;watchdog.claims=claims;
            watchdog.registry=worker.registry;watchdog.results=reporter;watchdog.enabled=true;watchdog.staleAfterSeconds=60;
            watchdog.stops=new HeldStops();watchdog.stops.dataSource=stores.source();watchdog.stops.host=store.host;
            if(!mode.equals("hold"))watchdog.sweep(); // The hold probe stops inside explicit control, before any orphan stop.
            write(mapper,directory,"recovered-"+mode+".json",Map.of("held",runtime.publicationHeld(new RunHandle(id,id)),
                    "head",store.find(id).orElseThrow().ready().head(),"builds",builds.get(),"owner",leases.ownerId()));
            if(mode.equals("hold"))worker.hold(new RunCommand.HoldWorkRun(id,command.work()));
            else if(Set.of("claim","observe").contains(mode)) {
                Path permit=directory.resolve("permit.json");long deadline=System.nanoTime()+Duration.ofSeconds(60).toNanos();
                while(!Files.isRegularFile(permit) && System.nanoTime()<deadline)Thread.sleep(25);
                worker.publish(mapper.readValue(Files.readAllBytes(permit),RunCommand.PublishWorkRun.class));
            } else worker.recover();
            write(mapper,directory,"published.json",Map.of("terminal",Objects.requireNonNull(store.find(id).orElseThrow().terminal()),
                    "builds",builds.get(),"reports",reports,"pending",store.pendingResults().stream().filter(result->result.runId().equals(id)).count()));
        }
        launcher.stopStreams();System.exit(0);
    }
    /** The tables of one worker process. */
    private record Stores(PGSimpleDataSource source,WorkRunStore runs,WorkspaceLeases leases,RunClaimStore claims) {
        static Stores on(PGSimpleDataSource source,ObjectMapper mapper,EncryptionService encryption) {
            WorkspaceLeases leases=new WorkspaceLeases();leases.dataSource=source;
            WorkRunStore runs=new WorkRunStore();runs.dataSource=source;runs.mapper=mapper;runs.encryption=encryption;runs.leases=leases;
            RunClaimStore claims=new RunClaimStore();claims.dataSource=source;
            return new Stores(source,runs,leases,claims);
        }
    }
    /** A worker on these tables, as a deployment wires it; its caller adds what launches and what reports. */
    private static WorkRunWorker worker(Stores stores,PublicationRuntime runtime) {
        HeldBuildUsers users=new HeldBuildUsers();users.dataSource=stores.source();users.runtime=runtime;users.registry=new RunRegistry();users.host=stores.runs().host;users.staleAfterSeconds=60;
        WorkPublicationClaims publications=new WorkPublicationClaims();
        publications.dataSource=stores.source();publications.store=stores.runs();publications.leases=stores.leases();publications.users=users;publications.host=users.host;
        WorkRunWorker worker=new WorkRunWorker();worker.hand=new WorkInHand();worker.elsewhere=new NothingElsewhere();worker.stored=new FakeStoredBuilds();worker.declined=new FakeDeclinedPermits();worker.places=new PublicationPlaces();worker.places.dataSource=stores.source();worker.places.host=users.host;worker.guests=new GuestRows();worker.guests.dataSource=stores.source();worker.guests.staleAfterSeconds=60;worker.guests.host=users.host;worker.users=users;worker.publications=publications;
        worker.store=stores.runs();worker.claims=stores.claims();worker.leases=stores.leases();
        worker.registry=users.registry;worker.runtime=runtime;worker.host=users.host;worker.staleAfterSeconds=60;
        worker.transcript=new RunTranscript(){@Override public void emit(RunEventRecord event,java.util.function.BiConsumer<Void,Throwable> done){done.accept(null,null);}};
        return worker;
    }
    static void write(ObjectMapper mapper,Path directory,String name,Object value) throws Exception {
        Object encoded=value;
        if(value instanceof Map<?,?> fields) {
            var root=mapper.createObjectNode();
            for(var entry:fields.entrySet())root.set((String)entry.getKey(),entry.getValue() instanceof RunResult result
                    ?mapper.readTree(mapper.writerFor(RunResult.class).writeValueAsBytes(result)):mapper.valueToTree(entry.getValue()));
            encoded=root;
        }
        Path staged=directory.resolve(name+".tmp");Files.write(staged,mapper.writeValueAsBytes(encoded));
        Files.move(staged,directory.resolve(name),StandardCopyOption.ATOMIC_MOVE);
    }
}
