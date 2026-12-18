/** A run worker's refusal of the repository's internet setting, in the operator's words. Any other detail is shown as it came. */
const REFUSALS: Record<string, string> = {
  agent_internet_needs_egress_proxy: 'This run worker has its egress proxy switched off (SPIRE_RUN_EGRESS_MODE), so it cannot hold the agent to the repository’s internet access. Switch it on, or choose As installed.',
  agent_internet_needs_unproxied_docker: 'This Docker run worker keeps the model key out of the agent (SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL), and then it cannot open other sites. Choose As installed or Off for the repository, or set the mode to REVIEWS.',
  agent_internet_behind_corporate_proxy: 'This run worker reaches the internet through a corporate proxy, and on Kubernetes the agent’s web access cannot go through one yet. Choose As installed or Off for the repository.',
};

export function runRefusal(detail: string | null): string | null {
  const name = Object.keys(REFUSALS).find(reason => detail?.includes(reason));
  return name ? REFUSALS[name] : null;
}
