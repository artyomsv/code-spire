import { n, e } from '../dsl.mjs';

export default {
  slug: 'system',
  title: 'The whole system',
  kicker: 'Four services around one message bus, one way in, and a disposable box for each agent run.',
  summary: 'This is the high-level picture. Each box has its own sheet. The services never call each other: every amber arrow is a message through Kafka.',
  size: [1440, 1000],
  groups: [],
  nodes: [
    n('browser', 'ext', 40, 130, 180, 70, 'Operator browser', ['the dashboard']),
    n('idp', 'ext', 40, 330, 180, 70, 'Identity provider', ['OIDC, one client', 'for each service']),
    n('forges', 'ext', 40, 530, 180, 80, 'Forges and trackers', ['GitHub, GitLab,', 'Bitbucket Cloud, Jira']),

    n('ui', 'service', 310, 130, 140, 480, 'spire-ui', ['its nginx is the', 'only way in', '', 'sheet 10']),

    n('gw', 'service', 560, 130, 230, 100, 'spire-gateway', ['checks webhooks,', 'owns the registrations', 'sheet 01']),
    n('or', 'service', 940, 130, 260, 100, 'spire-orchestrator', ['decides each next step,', 'serves the dashboard', 'sheet 02']),
    n('bus', 'topic', 560, 350, 640, 56, 'Kafka', ['25 topics: every message between services goes through here (sheet 12)']),
    n('run', 'service', 560, 520, 230, 100, 'spire-run-worker', ['places a run unit for', 'each run command', 'sheet 04']),
    n('rw', 'service', 940, 520, 260, 100, 'spire-review-worker', ['diff, context, LLM call,', 'posts to the forge', 'sheet 03']),

    n('unit', 'service', 560, 720, 230, 100, 'Run unit', ['containers on a Docker host,', 'or two pods in Kubernetes', 'sheets 05 to 09, 16']),
    n('pg', 'store', 940, 716, 260, 108, 'Postgres', ['one instance, one schema for each service:', 'gateway, orchestrator, worker, runworker']),

    n('fapi', 'ext', 1270, 130, 140, 100, 'Forge APIs', ['pull requests,', 'merge, labels,', 'comments']),
    n('llm', 'ext', 1270, 565, 140, 100, 'Model vendors', ['OpenAI,', 'Anthropic,', 'Gemini']),
  ],
  edges: [
    e('browser', 'ui', 'sync', 'HTTPS', { bo: -205 }),
    e('browser', 'idp', 'sync', 'sign-in'),
    e('forges', 'ui', 'sync', 'webhooks', { bo: 200 }),
    e('ui', 'gw', 'sync', '/webhooks, /gw', { ao: -190 }),
    e('ui', 'or', 'sync', '/api', { as: 'r', bs: 'b', ao: -110, bo: -90, seg: 0, at: 0.12 }),
    e('ui', 'rw', 'sync', '/wk', { as: 'r', bs: 't', ao: 60, bo: -90, seg: 0, at: 0.12 }),

    e('gw', 'bus', 'async', '3 topics', { bo: -205 }),
    e('or', 'bus', 'async', 'commands out, results in', { bo: 190, both: true }),
    e('bus', 'run', 'async', 'run commands in, results out', { ao: -205, both: true }),
    e('bus', 'rw', 'async', 'commands in, results out', { ao: 190, both: true }),

    e('run', 'unit', 'sync', 'Docker socket or Kubernetes API'),
    e('unit', 'forges', 'sync', 'git clone and push', { as: 'l', bs: 'b', seg: 0 }),
    e('or', 'fapi', 'sync'),
    e('rw', 'fapi', 'sync', '', { as: 'r', bs: 'b', ao: -35, bo: 35 }),
    e('rw', 'llm', 'sync', '', { ao: 30, bo: -15 }),
    e('unit', 'llm', 'sync', 'model calls', { as: 'b', bs: 'b', mid: 858, seg: 1 }),
  ],
  sections: [
    { h: 'The parts in one line each', wide: true, head: ['Part', 'Sheet', 'What it is responsible for'], rows: [
      ['`spire-ui`', '10', 'The dashboard, and the nginx that sends each URL prefix to its service.'],
      ['`spire-gateway`', '01', 'Receives webhooks, checks them against a registration, puts them on the bus.'],
      ['`spire-orchestrator`', '02', 'The core. Runs the review lifecycle and the factory pipeline, keeps settings and read models, serves the dashboard.'],
      ['`spire-review-worker`', '03', 'Does each review step that touches the outside world: diff, context, LLM call, comments.'],
      ['`spire-run-worker`', '04', 'Turns a run command into containers on a Docker host, or pods in Kubernetes, and reports the result.'],
      ['Run unit', '05', 'One set of containers for one agent run. Made from the five images below.'],
      ['Run unit on Kubernetes', '16', 'A unit as two pods and an anchor in a run namespace: reviews, specifications, plans, and a work item\'s builds, each kept on a disk or in a build store.'],
      ['`spire-publisher`', '06', 'Clones the repository, and is the only container that can push.'],
      ['`spire-model-proxy`', '07', 'Holds the model credential, so the agent does not.'],
      ['`spire-egress-proxy`', '08', 'The way out for the agent and the model proxy. Logs or refuses hosts. A repository can open more hosts for the agent that writes its code. The init container and the publisher reach the forge directly.'],
      ['`spire-agent-codex`, `spire-agent-claude-code`', '09', 'Run a coding CLI over the code, with no way to push.'],
    ] },
    { h: 'How the parts are coupled', items: [
      'Service to service: only Kafka. There is no HTTP call between two services.',
      'Dashboard to service: HTTP and WebSocket through nginx, by URL prefix (`/api`, `/gw`, `/wk`).',
      'Service to database: each service has its own schema and its own migrations in one Postgres instance.',
      'Run worker to run unit: on Docker, the Docker socket, environment variables, log streams and volumes, with no network call. On Kubernetes, the API server: Secrets, pods and pod logs.',
      'Agent to publisher: files in the `/handoff` volume only.',
      'Shared secrets: the orchestrator, the review worker and the run worker hold the same Tink keyset, because a command carries encrypted credentials. The gateway has its own keyset for webhook secrets.',
      'Shared code: every service is built on `spire-contract` (sheet 11).',
    ] },
    { h: 'Where the coupling is stronger than the design says', items: [
      'The orchestrator deletes rows in the schema of the review worker. This is the one direct database call between two services.',
      'The factory pipeline in the orchestrator is driven by timers that poll its tables, not by messages.',
<<<<<<< HEAD
      'The orchestrator is large: about 680 source files in 28 top-level packages, and 208 migrations through V216. Review delivery tracks deadlines in `review_status` and retains encrypted commands in `review_post_pending`. The reviewer and the factory live in the same service and the same schema.',
=======
      'The orchestrator is large: about 680 source files in 28 top-level packages, and 208 migrations through V217. Review delivery tracks deadlines in `review_status` and retains encrypted commands in `review_post_pending`. The reviewer and the factory live in the same service and the same schema.',
>>>>>>> spire-base-b1c250c0ec5ab37dc2340aa04fe19c48bfe09516
      'V164 queues run and charge changes for work-item readers. V194 adds `parked_fix_id` and `parked_available` to `work_delivery_effect` and notifies work-item readers when either changes. V195 adds notifications for run and pull request changes that affect Push again. V162 keeps superseded batches in `work_review_fix` and limits uniqueness to current batches. V196 restricts supersession to handed rounds without a fixed head. V197 records the unpublished delivery attempt on `factory_run`.',
      'The orchestrator and the review worker both need almost all forge and context adapters.',
      'Four Kafka topics have a writer but no reader, or a reader but no writer (sheet 12).',
    ] },
    { h: 'Two ways to deploy', head: ['', 'Docker Compose', 'Kubernetes (Helm)'], rows: [
      ['Services', 'ui, gateway, orchestrator, review worker, and the run worker behind the `factory` profile', 'ui, gateway, orchestrator, review worker, and the run worker when `runWorker.enabled`'],
      ['Run worker', 'Yes. It mounts the Docker socket of the host. It runs every kind of run. `SPIRE_RUN_REVIEW_CONCURRENCY` (2) and `SPIRE_RUN_BUILD_CONCURRENCY` (1) in `deploy/.env` say how many at once.', 'Off by default. It runs every kind of run that a model proxy can serve, as pods in a separate run namespace. A run that pushes and a work-item build keep their work on a claim (`runWorker.runs.disk`), and the quota of the namespace counts claims. `runWorker.replicas` (1, at most 12) says how many run workers there are, and `runWorker.reviewConcurrency` (2) and `runWorker.buildConcurrency` (1) how many runs each one does at once. The chart refuses a quota that is too small for all of them. Beside a run worker on a Docker host, set `runWorker.buildLane: "off"` here.'],
      ['Name of the host in the rows of the builds', 'The id of the Docker daemon. `SPIRE_RUN_HOST_ID` in `deploy/.env` replaces it. Podman needs one.', 'The name of the run namespace. `runWorker.hostId` replaces it. Set one when two clusters on one database have run namespaces with the same name: without it each one removes the builds of the other from the records.'],
      ['Way to a build store', 'Nothing to set. The containers that write and read the store are on the default bridge, so the store must answer there. For an `http` store they never use a company proxy; only the clone of a build that starts from a stored one does, as a tunnel.', 'Nothing to set for a store on a public address on port 443 or 80. For any other store, set `runWorker.runs.egress.store`: a block and a port, or the namespace, labels and port of its pods. It opens the store to four trusted pods only: the proxy pod, the gate, the publisher and the prepare pod of a verify (sheet 16). A corrected value also reaches a delivery that already waits.'],
      ['Postgres, Kafka', 'Containers in the stack', 'Bundled StatefulSets, or your own'],
      ['Identity provider', 'A Keycloak container', 'Your own by default'],
      ['TLS', 'An optional Caddy overlay', 'The Ingress'],
      ['Way in', 'The ui container, port 34700', 'One Ingress rule to the ui Service'],
    ] },
    { h: 'Ports on a developer machine', head: ['Part', 'Port'], rows: [
      ['Dashboard (Vite)', '34000'],
      ['Orchestrator', '34080'],
      ['Gateway', '34081'],
      ['Review worker', '34082'],
      ['Run worker', '34083'],
      ['Postgres, Redpanda', '34432, 34092'],
    ] },
    { h: 'The eleven images', wide: true, p: [
      'All eleven are public packages on GHCR, under `ghcr.io/artyomsv/`. One root `Dockerfile` builds the four services (`SERVICE=gateway`, `orchestrator`, `review-worker`, `run-worker`). `spire-ui`, `spire-publisher`, `spire-model-proxy`, `spire-egress-proxy` and the Codex and Claude Code agent images each have their own Dockerfile. `spire-agent-codex-java25`, the Codex agent with a JDK, is a stage of the Codex one. `docker.yml` builds `:edge` on each push to master. `release.yml` builds a signed version on a `v*` tag.',
    ] },
  ],
};
