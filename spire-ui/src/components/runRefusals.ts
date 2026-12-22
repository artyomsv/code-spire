/** A run worker's refusal to start a run, in the operator's words. Any other detail is shown as it came. */
const REFUSALS: Record<string, string> = {
  credential_proxy_required: 'This run is paid with an API key, and an API key is never put inside the agent. The run worker had no model proxy to hold it, so it did not start the run. On the run worker, set SPIRE_RUN_CREDENTIAL_PROXY_MODE to ALL and make sure that SPIRE_RUN_EGRESS_MODE is not off. If both are right, this harness cannot work with a model proxy: choose another harness. Or pay with a subscription seat.',
  agent_internet_needs_egress_proxy: 'This run worker has its egress proxy switched off (SPIRE_RUN_EGRESS_MODE), so it cannot hold the agent to the repository’s internet access. Switch it on, or choose As installed.',
  agent_internet_behind_corporate_proxy: 'This run worker reaches the internet through a corporate proxy, and on Kubernetes the agent’s web access cannot go through one yet. Choose As installed or Off for the repository.',
};

export function runRefusal(detail: string | null): string | null {
  const name = Object.keys(REFUSALS).find(reason => detail?.includes(reason));
  return name ? REFUSALS[name] : null;
}
