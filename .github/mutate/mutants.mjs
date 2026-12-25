const NET="\nnetworks:\n  default:\n    driver_opts:\n      # The firewall rule of this host lets only this bridge reach the first host (the guide, step 2). With another name the\n      # run worker reaches nothing. Never put a container of a run on this network.\n      com.docker.network.bridge.name: spire-worker\n";
const W='deploy/compose.worker.yml',G1='deploy/compose.ghcr.yml',H='deploy/compose.shared.yml',D='deploy/README.md';
const CW='bash ./deploy/compose-worker.sh',RENDER='bash ./deploy/helm/spire/tests/render.sh';
const ARCH=':spire-arch:test --rerun --tests *.DockerSocketMountsAreOptInTest --tests *.RunWorkerStopGraceTest --tests *.CredentialProxyDefaultTest';
const b=tests=>(id,expect,count,...edits)=>({id,tests,expect,count,edits});
const c=b(CW),a=b(ARCH),r=b(RENDER);
const RULE='! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP';
const IN_ENV='$'+'{SPIRE_SHARED_ADDRESS:?set in .env}',ANY='$'+'{SPIRE_SHARED_ADDRESS:-0.0.0.0}',FIRST='$'+'{SPIRE_SHARED_ADDRESS:?the private address of the first host}';
const V='$'+'{',GRACE=[W,'    stop_grace_period: 90s\n','    stop_grace_period: 10s\n'];
const MODE=[W,V+'SPIRE_RUN_CREDENTIAL_PROXY_MODE:-ALL}',V+'SPIRE_RUN_CREDENTIAL_PROXY_MODE:-REVIEWS}'],EGRESS=[W,V+'SPIRE_RUN_EGRESS_MODE:-report}',V+'SPIRE_RUN_EGRESS_MODE:-off}'];
export const G={one:[
 c('1-worker-lacks-a-variable',['has the variables of compose.ghcr.yml','gives them the same values'],0,[W,'      SPIRE_RUN_AGENT_MAX_TASKS: '+V+'SPIRE_RUN_AGENT_MAX_TASKS:-512}\n','']),
 c('2-value-is-not-passed-on',['gives them the same values (each.env)'],1,[W,V+'SPIRE_RUN_AGENT_CPU_MILLIS:-2000}','2000']),
 c('3-first-host-has-a-new-variable',['has the variables of compose.ghcr.yml','gives them the same values'],0,[G1,'      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n','      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n      SPIRE_TEST_NEW: TEST\n']),
 c('4-waits-for-a-service',['waits for no service of its own host'],0,[W,'    restart: unless-stopped\n','    restart: unless-stopped\n    depends_on: [postgres]\n']),
 c('5-other-broker-port',['its broker is the first host'],0,[W,'KAFKA_BOOTSTRAP_SERVERS: '+FIRST+':34792','KAFKA_BOOTSTRAP_SERVERS: '+FIRST+':9092']),
 c('6-keycloak-name-leads-here',['the name of the bundled Keycloak leads to the first host'],0,[W,'"host.docker.internal:'+FIRST+'"','"host.docker.internal:host-gateway"']),
 c('7-database-on-every-address',['opens two more ports, on one address'],2,[H,'"'+IN_ENV+':34732:5432"','"34732:5432"']),
 c('8-shared-address-has-a-default',['starts without SPIRE_SHARED_ADDRESS'],2,[H,'SHARED://'+IN_ENV,'SHARED://'+ANY],[H,'"'+IN_ENV+':34792:19092"','"'+ANY+':34792:19092"'],[H,'"'+IN_ENV+':34732:5432"','"'+ANY+':34732:5432"']),
 c('9-other-broker-memory',['changes only the listeners of the broker of compose.ghcr.yml'],0,[G1,'--memory=1G','--memory=2G']),
 c('10-inner-listener-is-lost',['and adds one'],2,[H,'INTERNAL://redpanda:9092,','']),
 c('11-first-host-alone-opens-the-database',['compose.ghcr.yml alone opens the dashboard and Keycloak only'],0,[G1,'    image: postgres:18.4-alpine\n','    image: postgres:18.4-alpine\n    ports: ["34732:5432"]\n']),
 c('12-partitions-have-a-default',['starts without SPIRE_RUN_TOPIC_PARTITIONS'],2,[H,V+'SPIRE_RUN_TOPIC_PARTITIONS:?set it in .env to at least the number of run workers}',V+'SPIRE_RUN_TOPIC_PARTITIONS:-1}']),
 c('13-version-has-a-default',['starts without SPIRE_VERSION'],0,[W,V+'SPIRE_VERSION:?the same version as on the first host}',V+'SPIRE_VERSION:-edge}']),
 a('14-no-profile',['everyServiceMountingTheDockerSocketIsBehindAProfile','theRunWorkerIsPresentInEachFileAndCarriesTheProfile'],0,[W,'    profiles: [factory]\n','']),
 a('15-short-stop-arch',['theRunWorkerHasNinetySecondsToStopInEachFile'],0,GRACE),
 c('15-short-stop-script',['same stop_grace_period'],0,GRACE),
 a('16-proxy-mode-arch',['everyShippedDefaultIsAll'],0,MODE),
 c('16-proxy-mode-script',['same values (default.env)'],0,MODE),
 a('17-egress-mode-arch',['everyComposeFileForwardsTheEgressMode'],0,EGRESS),
 c('17-egress-mode-script',['same values (default.env)'],0,EGRESS),
 r('18-shared-file-relaxes-the-guard',['compose.shared.yml mentions'],0,[H,'\n  postgres:\n','\n  # SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS\n  postgres:\n']),
 c('19-publisher-edge',['gives them the same values (default.env)'],0,[W,'spire-publisher:'+V+'SPIRE_VERSION}}','spire-publisher:edge}']),
 c('20a-no-bridge',['has the bridge spire-worker','sets and removes the rule for'],0,[W,NET,'']),
 c('20b-other-bridge',['has the bridge spire-worker','sets and removes the rule for'],0,[W,'com.docker.network.bridge.name: spire-worker','com.docker.network.bridge.name: spire-other']),
 c('21-no-rule-on-the-first-host',['sets and removes the rule for %i'],0,[D,'   PreUp = iptables -t raw -I PREROUTING ! -i %i -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n','']),
 c('22-rule-stays-on-the-second-host',['sets and removes the rule for spire-worker'],0,[D,'   PostDown = iptables -t raw -D PREROUTING '+RULE+'\n','']),
 c('23-rule-without-the-database',['sets and removes the rule for spire-worker'],0,[D,'PreUp = iptables -t raw -I PREROUTING '+RULE,'PreUp = iptables -t raw -I PREROUTING '+RULE.replace('34792,34732','34792')]),
]};
