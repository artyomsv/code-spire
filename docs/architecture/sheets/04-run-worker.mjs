import { n, e, g } from '../dsl.mjs';

const X = [408, 622, 836], Y = [130, 240, 350, 460], PW = 196, PH = 84;
const tin = (i, id, title, line) => n(id, 'topic', 48, 120 + i * 54, 226, 44, title, [line]);
const tout = (i, id, title, line) => n(id, 'topic', 1166, 120 + i * 54, 226, 44, title, [line]);
const lib = (i, title, line) => n(`l${i}`, 'lib', 52 + (i % 4) * 182, 668 + Math.floor(i / 4) * 68, 170, 54, title, [line]);

export default {
  slug: 'run-worker',
  title: 'spire-run-worker',
  kicker: 'It turns one run command into containers on a Docker host or pods in Kubernetes, and reads what they say.',
  summary: 'The run worker places a run unit for each run command: containers on a Docker host (sheet 05), or two pods in a run namespace (sheet 16). It follows the logs of the agent and the publisher, and reports the result. It runs no git and keeps no files. Its claims and leases are in Postgres, so any replica can clean up after another one.',
  size: [1440, 1080],
  groups: [
    g('rw', 390, 96, 660, 474, 'spire-run-worker', { subject: true }),
    g('inbus', 36, 96, 250, 246, 'Kafka: topics it reads'),
    g('outbus', 1154, 96, 250, 300, 'Kafka: topics it writes'),
    g('libs', 36, 644, 752, 228, 'Libraries it is built from'),
  ],
  nodes: [
    tin(0, 'i1', 'cs.run-commands', 'builds, drafts, verify'),
    tin(1, 'i2', 'cs.review-runs', 'harness reviews'),
    tin(2, 'i3', 'cs.run-control', 'every replica gets each record'),
    tin(3, 'i4', 'cs.harness-*-commands', 'image facts, seat sign-in'),

    tout(0, 'o1', 'cs.run-results', 'waits for the broker ack'),
    tout(1, 'o2', 'cs.run-events', 'transcript, may drop lines'),
    tout(2, 'o3', 'cs.run-verifications', 'verify results'),
    tout(3, 'o4', 'cs.harness-*-results', 'image facts, sign-in'),
    tout(4, 'o5', 'cs.dlq', 'records that failed'),

    n('d1', 'part', X[0], Y[0], PW, PH, 'RunDispatcher', ['the build lane,', '1 at a time by default']),
    n('d2', 'part', X[1], Y[0], PW, PH, 'ReviewRunDispatcher', ['the review lane,', '2 at a time for each replica']),
    n('ctl', 'part', X[2], Y[0], PW, PH, 'RunControlListener', ['cancel, steer,', 'hold, publish']),
    n('exec', 'part', X[0], Y[1], PW, PH, 'RunExecution', ['claims the run, acks,', 'takes the lease']),
    n('launch', 'part', X[1], Y[1], PW, PH, 'RunLauncher', ['RunUnitBuilder makes the spec,', 'Credentials decrypts'], { key: true }),
    n('rt', 'part', X[2], Y[1], PW, PH, 'WorkerRuntimes', ['SPIRE_RUN_RUNTIME picks', 'Docker or Kubernetes']),
    n('lease', 'part', X[0], Y[2], PW, PH, 'Leases and watchdog', ['heartbeat every 30 s,', 'orphan sweep every 5 min,', 'liveness down after 5 min unwritten']),
    n('har', 'part', X[1], Y[2], PW, PH, 'HarnessRegistry', ['Codex and Claude Code:', 'command line, hosts, parsing']),
    n('read', 'part', X[0], Y[3], PW, PH, 'Log readers', ['agent log to transcript,', 'publisher log to outcome']),
    n('out', 'part', X[1], Y[3], PW, PH, 'LaneResults', ['RunStarted, RunFinished,', 'RunFailed, artifacts']),

    n('pg', 'store', 48, 386, 226, 96, 'Postgres', ['schema runworker:', 'claims, leases, held work']),
    n('docker', 'ext', 800, 640, 180, 70, 'Docker daemon', ['through the socket']),
    n('unit', 'service', 800, 770, 180, 84, 'Run unit', ['init, agent, publisher,', 'proxies: sheet 05']),
    n('kapi', 'ext', 1166, 640, 226, 70, 'Kubernetes API', ['a namespaced Role']),
    n('kunit', 'service', 1166, 770, 226, 84, 'Run unit on Kubernetes', ['two pods and an anchor,', 'read-only runs: sheet 16']),

    lib(0, 'spire-contract', 'run commands, run results'),
    lib(1, 'spire-runtime', 'the RunRuntime port'),
    lib(2, 'spire-runtime-docker', 'containers, networks'),
    lib(3, 'spire-harness', 'the HarnessAdapter port'),
    lib(4, 'spire-harness-codex', 'drives codex exec'),
    lib(5, 'spire-harness-claude-code', 'drives claude -p'),
    lib(6, 'spire-secrets', 'SecretScrub'),
    lib(7, 'spire-encryption', 'Tink'),
    lib(8, 'spire-runtime-k8s', 'pods, policies, secrets'),
    lib(9, 'spire-object-store', 'one S3 bucket'),
  ],
  edges: [
    e('inbus', 'rw', 'async', 'reads', { ao: 0, bo: -114 }),
    e('rw', 'outbus', 'async', 'writes', { ao: -87, bo: 0 }),
    e('d1', 'exec', 'sync'),
    e('d2', 'exec', 'sync', '', { as: 'b', bs: 't', bo: 40, mid: 226 }),
    e('exec', 'launch', 'sync'),
    e('launch', 'rt', 'sync'),
    e('ctl', 'rt', 'sync'),
    e('launch', 'har', 'sync'),
    e('exec', 'lease', 'sync'),
    e('lease', 'pg', 'sync', 'JDBC', { as: 'l', bs: 'r', bo: -42 }),
    e('read', 'out', 'sync'),
    e('rt', 'docker', 'sync', 'docker.sock', { as: 'b', bs: 't', ao: -44 }),
    e('docker', 'unit', 'sync', 'starts'),
    e('rt', 'kapi', 'sync', 'HTTPS', { as: 'b', bs: 'l', ao: 70 }),
    e('kapi', 'kunit', 'sync', 'creates'),
  ],
  sections: [
    { h: 'What it is responsible for', items: [
      'It reads a run command, claims it in Postgres, and acks the record. A second delivery of the same command does nothing.',
      'It builds the run unit: an init container, the agent, the publisher, and the proxies. `SPIRE_RUN_RUNTIME` (`docker` or `kubernetes`, no default) picks where.',
      'It signs a Codex seat in: in a container on Docker, in one pod on Kubernetes.',
      'It follows two log streams at the same time. The agent log becomes the transcript. The publisher log becomes the outcome.',
      'It reports `RunStarted`, then one final result. Then it destroys the unit.',
      'A watchdog finds units that no live worker owns. It saves what it can and removes them.',
      'A worker that has not written its lease heartbeat for 5 minutes reports itself down on `/q/health/live` (`lease-heartbeat`): Kubernetes restarts it, and under Compose it exits by itself with code 3. So it is gone before a sibling\'s watchdog takes its leases at 10 minutes.',
      'When it stops, it cancels its open read-only units (reviews, specifications and plans) and reports each run as `worker_stopped`. A run whose agent has ended still reports its own result. It leaves builds alone.',
    ] },
    { h: 'What it does not do', items: [
      'It runs no git and has no working copy. An architecture test (`RunWorkerRunsNoGitTest`) checks this.',
      'It does not choose the credential. Each command carries its credentials, encrypted by the orchestrator.',
      'It does not parse a review. It hands the answer back as `RunReviewArtifact`.',
    ] },
    { h: 'Three lanes in', wide: true, head: ['Topic', 'Handler', 'Commands', 'How it is read'], rows: [
      ['`cs.run-commands`', '`RunDispatcher`', '`ExecuteRun`, `ExecuteWorkRun`, `ExecuteWorkDraftRun`, `VerifyWork`', 'Its own pool, without order. One build slot for each run or check, held to its end. `SPIRE_RUN_BUILD_CONCURRENCY`, default 1. It starts at the newest record.'],
      ['`cs.review-runs`', '`ReviewRunDispatcher`', '`ExecuteReviewRun`, `ExecuteUntrustedReviewRun`', 'Its own pool, so a review never waits behind a build. `SPIRE_RUN_REVIEW_CONCURRENCY`, default 2. It starts at the oldest record. The init of a review unit clones shallow: `SPIRE_RUN_REVIEW_CLONE_DEPTH`, default 100, and `0` clones everything.'],
      ['`cs.run-control`', '`RunControlListener`', '`CancelRun`, `SteerRun`, `HoldWorkRun`, `PublishWorkRun`', 'Each replica has its own consumer group, so every replica sees every record.'],
    ] },
    { h: 'One run, step by step', wide: true, head: ['Step', 'Class', 'What happens'], rows: [
      ['1. Claim', '`RunClaimStore`', 'Writes the claim, then acks the Kafka record.'],
      ['2. Check', '`RunExecution`', 'Looks for a cancel that arrived first. Takes the workspace lease.'],
      ['3. Build the spec', '`RunLauncher`, `RunUnitBuilder`', 'Decrypts the credentials. Asks the harness adapter for the command line and the allowed hosts.'],
      ['4. Start the unit', '`DockerRunRuntime` or `KubernetesRunRuntime`', 'Docker: volumes, init container, networks, proxies, publisher, agent. Kubernetes: the anchor, the policies, the Secrets, pod P, pod U (sheet 16). Emits `RunStarted`.'],
      ['5. Follow', 'two virtual threads', 'Agent log through the adapter to `cs.run-events`. Publisher log to `PublisherOutcome`.'],
      ['6. Collect', '`SidecarRecords`', 'Salvages the unit. Reads the egress proxy log and the model proxy log (on Kubernetes, the logs of pod P, and of pod W when the agent may open the web).'],
      ['7. Release', '`UnitRelease`', 'Destroys the unit. If the salvage failed, it keeps the unit for a later try. If the worker stops, it leaves a read-only unit alone.'],
      ['8. Report', '`LaneResults`', 'Writes the final result to `cs.run-results` and waits for the ack. If the worker stops, the read-only unit is stopped after that, and the next worker removes it.'],
    ] },
    { h: 'Data it owns', p: [
<<<<<<< HEAD
      'Postgres schema `runworker`, eight migrations through V8 including `run_claim`, `run_lease`, `work_run`, `work_publication_revocation`, `work_verify`, and the columns that say when a held build\'s kept work was released, which arm holds it, and when nothing of a check was left.',
      'V8 adds the nonterminal `parked` state to `work_run`. The worker retains the encrypted execution, checkpoint and spent permit. A separate outbox on that row tracks the encrypted notice, storage checks, checkpoint loss and acknowledgement. Only the owning runtime arm advertises availability.',
=======
      'Postgres schema `runworker`, eight migrations: `run_claim`, `run_lease`, `work_run`, `work_publication_revocation`, `work_verify`, and the columns that say when a held build\'s kept work was released, which arm holds it, and when nothing of a check was left. V8 adds `build_store`, this worker\'s copy of the build stores, and the object of a held build in `work_run`.',
      'It reads the build stores from `cs.build-stores` (not drawn). `HeldObjectSweep` deletes the objects of released builds. No build is put in a store yet.',
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
      'A held build that can no longer be published keeps its work for `SPIRE_RUN_HELD_RETENTION` (7 days), on both arms. Then a sweep removes it.',
      'Secrets never reach the log. `SecretLogFilter` and `SecretScrub` remove every live secret from log lines.',
    ] },
    { h: 'Coupling to watch', items: [
      'On Docker it needs the Docker socket of its host. On Kubernetes the Helm chart deploys it (`runWorker.enabled`, off by default) with a namespaced Role on a separate run namespace, and it runs proxied reviews, specifications, plans, `/fix` runs and every build of a work item: its first build, a later plan step, a retried build and a land fix. Beside a Docker run worker, set `SPIRE_RUN_BUILD_LANE=off` on it: all run workers share one consumer group on `cs.run-commands`.',
      'The chart sets both slot numbers (`runWorker.buildConcurrency`, `runWorker.reviewConcurrency`) and refuses a quota that cannot hold them (sheet 16). On Docker nothing checks the host.',
      'It reports its build slots to `cs.run-worker-status` (not drawn) after its startup checks, every 30 s, and as 0 when it stops. The orchestrator sends no more specifications, plans, work-item builds and checks than that. A `/fix` and a manual run are sent at once.',
      'A stop of the worker loses every running build, `/fix` and check, so more slots can lose more. Reviews, specifications and plans are reported as stopped.',
      'On Kubernetes it runs a cluster self-check before it takes a run (sheet 16). A cluster that fails it stops the startup.',
      'It pulls a unit image only when the daemon does not have it. A new image version needs a pin or a manual pull.',
      'The publisher, egress proxy and model proxy images are settings of this service (`SPIRE_PUBLISHER_IMAGE`, `SPIRE_RUN_EGRESS_IMAGE`, `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`).',
      'It must hold the same Tink keyset as the orchestrator to decrypt the credentials in a command.',
    ] },
  ],
};
