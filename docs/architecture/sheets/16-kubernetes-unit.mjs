import { n, e, g } from '../dsl.mjs';

const obj = (i, id, title, line) => n(id, 'store', 260 + i * 240, 740, 210, 70, title, [line]);

export default {
  slug: 'kubernetes-unit',
  title: 'The run unit on Kubernetes',
  kicker: 'The same review unit as sheet 05, as two pods and an anchor in a separate run namespace.',
  summary: 'On Kubernetes (`SPIRE_RUN_RUNTIME=kubernetes`, module `spire-runtime-k8s`) the run worker runs proxied units: reviews, specifications, plans, runs that push at once (`/fix`), and a work item\'s builds. A network policy selects pods, not containers, so the unit is two pods: pod P holds the model credential, pod U holds the code. In pod U only the fetch init container holds a credential, and it exits before the agent starts: the reviewer token for a read-only run, or, for a run that pushes, the machine token that can also push. The worker deletes that Secret when the agent starts. Each pod first proves that its network is closed. The publisher of a run that pushes is not in pod U: it gets pod B, after pod U has ended, with the work on a disk between them. A held build gets a gate pod in place of pod B, and is then parked: only its anchor and its disk stay. A parked build is checked by two more pods, one after the other, on a disk of their own. A build that continues another run mounts that run’s claim read-only in its clone, and in the seal of its proxy pod so both pods land where the claim is. An unproxied run is refused (`kubernetes_requires_credential_proxy`).',
  size: [1440, 980],
  groups: [
    g('podu', 240, 96, 460, 600, 'Pod U "unit": the code, a clone token in init', { subject: true }),
    g('podp', 780, 96, 440, 380, 'Pod P "proxy": the model credential', { subject: true }),
    g('podb', 780, 520, 440, 170, 'Pod B "publisher": only for a run that pushes, after pod U', { subject: true }),
  ],
  nodes: [
    n('rw', 'service', 36, 140, 170, 430, 'spire-run-worker', ['makes the objects,', 'reads the pod logs,', 'deletes the anchor']),
    n('kapi', 'ext', 36, 640, 170, 70, 'Kubernetes API', ['a namespaced Role']),

    n('sealu', 'part', 260, 140, 420, 50, 'seal (init 1)', ['proves that U reaches only pod P']),
    n('agent', 'part', 480, 220, 200, 90, 'agent', ['placeholders only,', 'calls spire-model:8080']),
    n('fetch', 'part', 260, 360, 200, 90, 'fetch (init 2)', ['clone token, clones', 'through the fetch proxy'], { key: true }),
    n('fclosed', 'part', 260, 480, 200, 90, 'fetch-closed (init 3)', ['closes the fetch proxy,', 'proves :8889 is dead']),
    n('pub', 'part', 480, 480, 200, 90, 'publisher', ['read-only runs: a', 'sidecar, publish-none']),
    n('vols', 'part', 260, 600, 420, 70, 'Volumes', ['/inputs: a Secret, agent only, read-only;', 'workspace, handoff: node disk (push: a claim);', 'checkpoint: the claim of the build before, read-only, fetch only']),

    n('sealp', 'part', 800, 140, 400, 50, 'seal (init)', ['proves the policy of pod P is in force;', 'mounts the checkpoint claim, so P lands where it is']),
    n('mp', 'part', 800, 220, 190, 90, 'model-proxy :8080', ['holds the model key', 'or the seat token'], { key: true }),
    n('ep', 'part', 1010, 220, 190, 90, 'egress-proxy :8888', ['declared hosts,', 'loopback only']),
    n('fp', 'part', 800, 360, 190, 90, 'fetch-proxy :8889', ['forge host only,', 'exits on :8890']),

    n('sealb', 'part', 800, 570, 190, 90, 'seal (init)', ['proves the policy', 'of pod B is in force']),
    n('pubb', 'part', 1010, 570, 190, 90, 'publisher', ['git write token,', 'gates and pushes'], { key: true }),

    n('vendor', 'ext', 1290, 220, 120, 90, 'Model vendor', ['OpenAI or', 'Anthropic']),
    n('forge', 'ext', 1290, 360, 120, 90, 'Forge', ['git over', 'HTTPS']),

    obj(0, 'anchor', 'Anchor ConfigMap', 'unit-<d>: owns every object'),
    obj(1, 'secrets', 'Secrets', 'one for each container'),
    obj(2, 'pol', 'NetworkPolicies', 'one for each pod'),
    obj(3, 'deny', 'default-deny', 'from the chart, once'),
  ],
  edges: [
    e('rw', 'kapi', 'sync', 'create, watch, logs'),
    e('kapi', 'podu', 'sync', '', { as: 'r', bs: 'l', bo: 279 }),
    e('agent', 'mp', 'sync', 'spire-model:8080'),
    e('mp', 'ep', 'sync', 'loopback'),
    e('ep', 'vendor', 'sync', '443'),
    e('fetch', 'fp', 'sync', 'spire-fetch:8889'),
    e('fp', 'forge', 'sync', '443'),
    e('pubb', 'forge', 'sync', 'push'),
  ],
  sections: [
    { h: 'Who holds what', wide: true, head: ['Pod', 'Container', 'Image, command', 'Credential'], rows: [
      ['P', '`seal` (init)', '`spire-publisher`, `spire-seal`', 'none. For a build that starts from a checkpoint it mounts that claim read-only and reads nothing: the mount makes the scheduler choose the node of the claim.'],
      ['P', '`model-proxy`', '`spire-model-proxy`', 'The model key, or the access token and account id of a seat.'],
      ['P', '`egress-proxy`', '`spire-egress-proxy`', 'none. It accepts connections from its own pod only.'],
      ['P', '`fetch-proxy`', '`spire-egress-proxy`, `spire-fetch-proxy`', 'none. It lets through the forge host only, and exits when a connection reaches port 8890 or at its deadline.'],
      ['U', '`seal` (init)', '`spire-publisher`, `spire-seal`', 'none'],
      ['U', '`fetch` (init)', '`spire-publisher`, the init command', 'The token of the clone, through `spire-fetch:8889`: the reviewer token, or the machine token of a run that pushes. A conflict repair also merges the base commit here.'],
      ['U', '`fetch-closed` (init)', '`spire-publisher`, `spire-fetch-closed`', 'none. No agent starts until port 8889 refuses.'],
      ['U', '`publisher`', '`spire-publisher`, `spire-publish-none --stay-until-term`', 'none. A native sidecar: it prints the artifact once and waits for `TERM`.'],
      ['U', '`agent`', '`spire-agent-codex` or `spire-agent-claude-code`', 'Placeholders only.'],
      ['B', '`seal` (init)', '`spire-publisher`, `spire-seal`', 'none'],
      ['B', '`publisher`', '`spire-publisher`, `spire-publish --agent-ended`', 'The git write secret. This Secret exists only while pod B does.'],
    ] },
    { h: 'Start order', items: [
      'The anchor ConfigMap `unit-<d>` first. It owns every later object, so one delete removes the unit. `<d>` is a digest of the run id.',
      'The two NetworkPolicies, the Secrets (the environment of each container, and the inputs), then pod P, then pod U.',
      'The seal of each pod must see 5 closed rounds in a row, 250 ms apart, before it passes. It fails after 60 s, and the run fails `RUNTIME_UNAVAILABLE`.',
      'Init containers run in order. So no container of U that holds code or a credential starts before the seal passes.',
    ] },
    { h: 'A run that pushes: pod B', items: [
      'Pod U has no publisher, and its `/handoff` is the claim `unit-<d>-handoff` (`runWorker.runs.disk`), not a folder that ends with the pod.',
      'When pod U has ended, the run worker makes pod B `unit-<d>-publish`, its policy and its Secret. Until then the worker keeps it in memory. The clone uses the same token, so the worker deletes the Secret of `fetch` as the agent starts, and stops the run if it cannot.',
      'Pod B reads the work read-only, clones, checks and pushes. The worker waits for its end, reads its log once and deletes the Secret.',
      'If the worker dies while pod B works, the orphan watchdog waits for pod B and reports what it did.',
    ] },
    { h: 'A held build: gate, park, permit', items: [
      'A work item\'s build is created with its publication binding on the anchor (`dev.codespire/publication-hold`). Its pod U is as for a run that pushes.',
      'When pod U has ended, the run worker makes pod G `unit-<d>-gate`: `spire-publish-held --agent-ended`. It checks the work, prints the checkpoint, and pushes nothing. With a build store selected it then sends one encrypted copy there: its Secret has the signed link and the key of that one build. When the answer of the gate is lost, the worker removes its pod and makes it once more, without the link and the key. The pod that pushes is never made twice.',
      'Then the unit is parked: every pod, Secret and policy is deleted. The anchor and the claim stay. A build that keeps a pod or a Secret is not reported ready.',
      'A permit writes its id on the anchor, and then makes pod B with `spire-publish-permitted` from the unit that the worker stored. Any worker can do this, also after a restart.',
      'A second call with the same permit reads the pod that exists. A pod that is gone with the permit on the anchor ends the publication as not known, and no second pod is made.',
      'A cancel leaves the pod B of a permit, because the watchdog cancels every abandoned held unit at each sweep.',
    ] },
    { h: 'A verify of a parked build', items: [
      'One attempt gets a claim `unit-<d>-verify-<a>` and two pods. They are not in the drawing.',
      'The prepare pod runs `spire-verify-prepare` after a seal. It holds the forge credential in the Secret `unit-<d>-env-verify-<a>`, reads the handoff and writes a clean copy of the code to the claim.',
      'The worker reads its result, deletes the Secret, the pod and its policy, and waits until they are gone. If it cannot, no check runs.',
      'The checks pod runs each command as an init container, and the last as its container, in the agent image. It has no Secret, no token and no handoff. Its policy opens DNS only.',
      'When the repository’s internet setting is a list or Open, a web proxy pod of the attempt starts after the prepare pod is gone and before the checks pod. The checks may open that pod alone, and it filters by host name.',
      'One time limit covers both pods. On a timeout or a stop the worker reads the exit codes and the last output lines first, and deletes the pod after.',
      'A permit removes what a verify left before it writes its mark.',
    ] },
    { h: 'The policies of a unit', wide: true, head: ['Policy', 'Selects', 'Allows'], rows: [
      ['`unit-<d>-unit-policy`', 'pod U', 'Egress to its own pod P only, on TCP 8080, 8889 and 8890. No DNS. No ingress.'],
      ['`unit-<d>-proxy-policy`', 'pod P', 'Ingress from its own pod U only, on the same ports. Egress to DNS, and TCP 443 and 80 to public addresses by default: every address except the private, link-local, CGNAT and loopback ranges and the chart\'s `runWorker.runs.egress.deniedCidrs`. Each block in `runWorker.runs.egress.extraCidrs` is allowed too, for a self-hosted forge on a private address (deploy/README.md).'],
      ['`unit-<d>-publish-policy`', 'pod B', 'No ingress. The same egress as pod P.'],
      ['`unit-<d>-verify-<a>-prepare-policy`', 'the prepare pod of a verify', 'No ingress. The same egress as pod P.'],
      ['`unit-<d>-verify-<a>-checks-policy`', 'the checks pod of a verify', 'No ingress. Egress to DNS only.'],
      ['`unit-<d>-gate-policy`', 'pod G', 'No ingress. The same egress as pod P.'],
      ['`runWorker.runs.egress.store`', 'pods P, G, B and the prepare pod', 'A chart value, not a policy: one more egress rule in their policies, to a build store on a private address or in the cluster.'],
      ['`unit-<d>-to-web-policy`', 'pod U', 'Only with a web pod: egress to its own pod W on TCP 8891.'],
      ['`unit-<d>-web-policy`', 'pod W', 'Ingress from its own pod U on TCP 8891. Egress to DNS and to public addresses on TCP 443 and 80, and for a list of hosts to `runWorker.runs.egress.agentCidrs`.'],
    ] },
    { h: 'Pod W, the web proxy', items: [
      'It exists only when the repository lets the agent open a list of hosts or every site, and only for a run that writes code.',
      'It runs one tinyproxy on port 8891 after a seal, on the node of pod P. It holds no credential.',
      'It is not in the drawing. The agent reaches it as `spire-web`; its model calls still go to pod P.',
    ] },
    { h: 'What the seal checks', items: [
      'A canary must fail: the run worker listens on its own pod IP (chart value `sealCanaryPort`). Pod U also probes the API server address.',
      'A node canary must fail: the kubelet port 10250 on the node of the pod (`SPIRE_RUN_K8S_SEAL_NODE_CANARY`, `kubelet` or `none`).',
      'A control must succeed: `spire-model:8080` for pod U, cluster DNS for pod P. Without it, a network that is not ready yet would read as closed.',
    ] },
    { h: 'Why it is built this way', items: [
      'A NetworkPolicy selects pods, not containers. One pod could not keep the agent away from the egress proxy, as the Docker unit does.',
      'Pod U runs on the node of pod P (a required pod affinity). The hop from the agent to the model proxy is plain HTTP and carries the code and the prompts.',
      'Pod P prefers a node with no pod P of another unit (a preferred pod anti-affinity), so units spread over the nodes. Without it the scheduler put every unit on one node. Preferred only, so a one-node cluster still places every unit.',
      'Two policies for each unit pair U with its own P. The agent of one unit cannot reach the model proxy of another and spend its credential.',
      'The fetch proxy closes for good. A pod with `restartPolicy: Never` does not start an exited container again.',
    ] },
    { h: 'Seat sign-in on Kubernetes', p: [
      'A Codex seat signs in as one pod, `signin-<digest>`: a seal, the sign-in command of the harness, and `spire-courier` as a native sidecar. The arm makes a policy for that pod: DNS, and TCP 443 to public addresses.',
      'The courier seals the result to a one-time RSA public key of the run worker and prints one line of ciphertext. The run worker reads that log line and opens it with a key that it keeps in memory only.',
    ] },
    { h: 'Slots and the quota', items: [
      'The run worker does `runWorker.reviewConcurrency` reviews (2) and `runWorker.buildConcurrency` factory runs (1) at once. A specification, a plan, a build, a `/fix` and a check each take one build slot until they end.',
      'The chart puts a ResourceQuota on the run namespace (`runWorker.runs.quota`). It refuses to render when a key is too small for every slot at work and one seat sign-in. Each slot counts as a pod U, a pod P and a pod W. It reads whole numbers only (`14`, `500m`, `5Gi`, `512Mi`) and does not check a key in another form.',
      'A build slot counts two claims. A build that starts from an earlier one has its own disk and that build\'s, each of `runWorker.runs.disk.size`. A check has the build\'s disk and one of its own, always 2Gi.',
      'A parked build keeps one claim more, outside the slots. The publisher pod of a permit takes no slot. The chart counts neither.',
    ] },
    { h: 'The self-check at startup', p: [
      'Before the run worker takes a run, `ClusterSelfCheck` checks the Kubernetes version (1.29 or later), the verbs of its Role, the `default-deny` policy, and three probe pods for egress, the canary and ingress (`spire-listen` is their target). Before the probes, when no storage class is named, it makes one claim and writes the class the cluster gave it to the log (`SelfCheckStorage`); no class is a warning, never a refusal, because reviews need no disk. A failure stops the startup with one sentence for each reason (`SPIRE_RUN_K8S_SELF_CHECK`, `enforce` or `skip`).',
    ] },
    { h: 'Coupling to watch', items: [
      'The cluster network plugin must enforce NetworkPolicy. On kube-router a new pod is open for about one second although its policy exists first. The seal is the guard for that.',
      'Each container environment is a Secret, so credentials sit in etcd for the life of the unit.',
      'A Secret holds at most 1 MiB. Inputs above 768 KiB are refused before any object exists.',
      'Proven on kind in CI, on a homelab k3s and on `spired.dev`. Not on DOKS, and not with a node-local DNS cache.',
    ] },
  ],
};
