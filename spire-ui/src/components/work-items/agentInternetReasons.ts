/** Why a save of a repository's internet setting was refused, in the operator's words. */
export const AGENT_INTERNET_REASONS: Record<string, string> = {
  agent_internet_invalid: 'Choose what the agent may open: as installed, off, a list of hosts, or every site.',
  agent_internet_hosts_empty: 'A list needs at least one host.',
  agent_internet_hosts_too_many: 'A list holds at most 50 hosts.',
  agent_internet_host_invalid: 'Each host is a name such as registry.npmjs.org, or *.example.com for every name below it. No address, port or path.',
  agent_internet_changed: 'Someone else saved the internet access while this form was open. Reload it and try again.',
};
