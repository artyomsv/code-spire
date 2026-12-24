import { n, e, g } from '../dsl.mjs';

export default {
  slug: 'run-unit',
  title: 'The run unit',
  kicker: 'Five small images work together for one run. Each one holds only what it needs.',
  summary: 'This sheet shows a review run with the credential proxy on (the default). The agent reads code from an untrusted branch, so it gets no real credential and no route to the internet. The four sheets after this one show each image alone.',
  size: [1440, 850],
  groups: [
    g('unit', 280, 104, 960, 624, 'One run unit: made for one run, destroyed after it', { subject: true }),
  ],
  nodes: [
    n('rw', 'service', 36, 150, 150, 486, 'spire-run-worker', ['makes the unit,', 'follows two logs,', 'destroys the unit']),

    n('agent', 'service', 300, 150, 300, 110, 'Agent', ['spire-agent-codex or spire-agent-claude-code', 'holds a placeholder, not a credential']),
    n('mp', 'service', 730, 150, 190, 110, 'Model proxy', ['spire-model-proxy', 'holds the model key'], { key: true }),
    n('ep', 'service', 1050, 150, 170, 110, 'Egress proxy', ['spire-egress-proxy', 'lets declared', 'hosts through']),
    n('vendor', 'ext', 1290, 150, 120, 110, 'Model vendor', ['OpenAI or', 'Anthropic']),

    n('inp', 'store', 300, 360, 140, 84, '/inputs', ['review files']),
    n('ws', 'store', 460, 360, 140, 84, '/workspace', ['the clone']),
    n('hand', 'store', 730, 360, 190, 84, '/handoff', ['bundles, artifact, DONE']),

    n('init', 'service', 300, 540, 300, 96, 'Init container', ['spire-publisher image, spire-clone', 'runs first, then exits'], { key: true }),
    n('pub', 'service', 730, 540, 190, 96, 'Publisher', ['spire-publisher', 'no credential on a review']),
    n('forge', 'ext', 1290, 540, 120, 96, 'Forge', ['git over', 'HTTPS']),

    n('note', 'note', 960, 344, 0, 0, 'A build run is different', [
      'It has the model proxy too, by default.',
      'The agent holds a placeholder.',
      'A web proxy, spire-web:8891, can let',
      'the agent open sites, such as those',
      'that serve packages.',
      'The publisher holds the git credential',
      'and pushes the branch.',
    ]),
  ],
  edges: [
    e('rw', 'agent', 'sync', 'command, env', { ao: -188, dx: -8 }),
    e('rw', 'init', 'sync', 'starts first', { ao: 195, dx: -8 }),
    e('agent', 'mp', 'sync', 'agent network\nspire-model:8080'),
    e('mp', 'ep', 'sync', 'model network\nspire-egress:8888'),
    e('ep', 'vendor', 'sync', '443'),
    e('inp', 'agent', 'file', 'read-only', { as: 't', bs: 'b', bo: -80 }),
    e('agent', 'ws', 'file', '', { as: 'b', bs: 't', ao: 80, both: true }),
    e('agent', 'hand', 'file', 'bundles', { as: 'b', bs: 't', ao: 140, mid: 312, seg: 1 }),
    e('init', 'inp', 'file', 'copies in', { as: 't', bs: 'b', ao: -80 }),
    e('init', 'ws', 'file', 'clone', { as: 't', bs: 'b', ao: 80 }),
    e('hand', 'pub', 'file', 'read-only'),
    e('init', 'forge', 'sync', 'git clone, fetch', { as: 'b', bs: 'b', mid: 684, seg: 1 }),
    e('pub', 'forge', 'sync', 'git push (build runs)'),
  ],
  sections: [
    { h: 'Who holds what', wide: true, head: ['Container', 'Image', 'Mounts', 'Network', 'Credential'], rows: [
      ['Init', '`spire-publisher`, script `spire-clone`', '`/workspace` and `/inputs` read-write', 'default bridge', 'The clone secret. Today this is the same machine-account secret as the write one.'],
      ['Agent', '`spire-agent-codex` or `spire-agent-claude-code`', '`/workspace` and `/handoff` read-write, `/inputs` read-only', 'the agent network only, when the egress mode is not `off`. It is internal and has no route out.', 'A placeholder when the model proxy is on. A seat when it is not. Never an API key.'],
      ['Publisher', '`spire-publisher`', '`/handoff` read-only. It never mounts `/workspace` or `/inputs`.', 'default bridge', 'The git write secret in a build run. None on a review (`spire-publish-none`). On Kubernetes the publisher of a run that pushes starts after the agent, in its own pod (sheet 16).'],
      ['Model proxy', '`spire-model-proxy`', 'none', 'the agent network and the model network', 'The real model key, or the access token and account id of a seat.'],
      ['Egress proxy', '`spire-egress-proxy`', 'none', 'default bridge, and the agent network or the model network', 'None.'],
      ['Web proxy, only in a run that writes code beside a model proxy', '`spire-egress-proxy`, as `spire-web`', 'none', 'default bridge and the agent network, never the model network', 'No model or forge credential. Its configuration can hold the login of a corporate proxy.'],
    ] },
    { h: 'A finished build in a build store', wide: true, head: ['Container', 'Image', 'Mounts', 'Network', 'Credential'], rows: [
      ['Upload, after the agent and the publisher have ended', '`spire-publisher`, script `spire-handoff-store`', '`/handoff` read-only', 'default bridge', 'A signed link that writes one object, and the data key of this build. No forge credential. It is removed when it has ended; when Docker refuses that, it stays until the next removal of the build.'],
      ['Publisher of a delivery that reads the store', '`spire-publisher`', 'nothing of the build', 'default bridge', 'The git write secret, a signed link that reads the object, and the data key. It stays until the build is released, or until its permit was given back.'],
    ] },
    { h: 'Start order', items: [
      'Volumes: `workspace`, `handoff`, and `inputs` for a review.',
      'The init container. For a review, the input files are copied into it first. It clones, then exits. It has 15 minutes. A review clones only the head and the target branch, deep enough that their merge base is whole; a build, a land fix and a fork clone everything. A run that repairs a conflict also gets the base commit merged here, before the agent starts; `.git/spire-conflicts` lists the files that conflicted.',
      'Networks and proxies, when the egress mode is not `off`.',
      'The publisher, then the agent.',
    ] },
    { h: 'Why it is built this way', items: [
      'The agent runs code and reads text that a stranger may have written. So it gets no git credential and no API key.',
      'Work leaves the agent only as git bundles in `/handoff`. The publisher checks each bundle before it pushes.',
      'The web proxy is a container of its own, so traffic that the agent chooses never meets the way to the model. The internet setting of the repository says what it opens. With no setting, it opens every host under `report`, and does not exist under `enforce`.',
      'The model proxy lets through only the model paths that the harness declares. A stolen placeholder is worth nothing.',
      'A fork pull request is refused (`fork_requires_credential_proxy`) when no model proxy can hold the credential.',
    ] },
    { h: 'Settings that change the picture', head: ['Setting', 'Values', 'Effect'], rows: [
      ['`SPIRE_RUN_EGRESS_MODE`', '`off`, `report`, `enforce`', '`report` logs every host. `enforce` refuses a host that the harness did not declare. On the way to the model, a proxied unit always enforces.'],
      ['`SPIRE_RUN_CREDENTIAL_PROXY_MODE`', '`OFF`, `REVIEWS`, `ALL`', '`ALL` is the default: every run gets a model proxy. A run on an API key without one is refused (`credential_proxy_required`).'],
    ] },
    { h: 'Coupling to watch', items: [
      'The init container and the publisher reach the forge directly, on the default bridge. The egress proxy does not see them.',
      'One machine-account secret fills the clone slot and the push slot today. So the init container also holds a token that can write.',
      'This sheet is the Docker form. On Kubernetes a read-only unit (a review, a specification or a plan) is two pods, and the clone goes through a fetch proxy that closes before the agent starts (sheet 16). Build runs have no Kubernetes form.',
      'Codex and Claude Code declare a model route. Any other harness runs without the model proxy, so only on a seat.',
    ] },
  ],
};
