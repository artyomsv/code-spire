/** One tool that a check can have, as the server offers it. */
export interface ToolOffer {
  id: string;
  label: string;
  group: string;
  /** A check has at most one tool of a kind. */
  kind: string;
  /** The kinds that the check must have too. */
  needs: string[];
  /** One sentence about a security fault, or null. */
  fault: string | null;
}

/** One check of the form. The key stays with it when it moves. */
export interface CheckEntry {
  key: number;
  command: string;
  /** Tool ids. None is the agent image. */
  tools: string[];
}

/** One check as it is saved or bound: the command, and the ids of its tools. */
export interface CheckWithTools {
  command: string;
  tools: string[];
}

const KIND_WORDS = new Map([['JDK', 'JDK'], ['MAVEN', 'Maven'], ['GRADLE', 'Gradle'], ['KOTLIN', 'Kotlin'], ['NODE', 'Node'], ['YARN', 'Yarn'], ['PNPM', 'pnpm']]);
const kindWord = (kind: string) => KIND_WORDS.get(kind) ?? kind;
const oneOf = (kind: string) => kind === 'JDK' ? 'a JDK' : kindWord(kind);

/** A tool by its label; by its id when this version does not have it, or when the offers are not read yet. */
export const toolName = (id: string, offers: ToolOffer[] | undefined) => offers?.find(offer => offer.id === id)?.label ?? id;

/** The tool of this check that keeps the offer out, because it is of the same kind. */
export function takenBy(offer: ToolOffer, tools: string[], offers: ToolOffer[]): ToolOffer | undefined {
  return offers.find(other => other.kind === offer.kind && other.id !== offer.id && tools.includes(other.id));
}

const needs = (name: string, kind: string) => `${name} needs ${oneOf(kind)}. Add ${oneOf(kind)} to this check`;

/** Why the server refuses these tools, in its own order, or null. Nothing is known before the offers are read. */
export function toolProblem(tools: string[], offers: ToolOffer[] | undefined): string | null {
  if (!offers) return null;
  const chosen: ToolOffer[] = [];
  for (const id of tools) {
    const offer = offers.find(candidate => candidate.id === id);
    if (!offer) return `This version does not have the tool ${id}. Remove it from this check.`;
    chosen.push(offer);
  }
  const twice = chosen.find((offer, index) => chosen.slice(0, index).some(other => other.kind === offer.kind));
  if (twice) return `This check has more than one ${kindWord(twice.kind)}. Keep one.`;
  for (const offer of chosen) {
    const missing = offer.needs.find(kind => !chosen.some(other => other.kind === kind));
    if (missing) return `${needs(offer.label, missing)}.`;
  }
  return null;
}

/** The server's refusal `verify_tools:<number>:<rule>:…` in words; null for a rule that has none here. */
export function refusedTools(payload: string): string | null {
  const [number, rule, subject, kind] = payload.split(':');
  const where = `Check ${number} of the build setup`;
  if (rule === 'tool_unknown' && subject) return `${where} uses the tool ${subject}, which this version does not have. Remove it from the check.`;
  if (rule === 'tool_kind_twice' && subject) return `${where} has more than one ${kindWord(subject)}. Keep one.`;
  if (rule === 'tool_needs' && subject && kind) return `${where}: ${needs(subject, kind)}.`;
  return null;
}

/** The form's checks. An older server sends no tools, and a check without a list runs in the agent image. */
export const entriesOf = (commands: string[], tools: string[][] | undefined): CheckEntry[] =>
  commands.map((command, key) => ({ key, command, tools: tools?.[key] ?? [] }));

export function withNewCheck(checks: CheckEntry[]): { checks: CheckEntry[]; key: number } {
  const key = Math.max(-1, ...checks.map(check => check.key)) + 1;
  return { checks: [...checks, { key, command: '', tools: [] }], key };
}

/** The check at `index` one place up (-1) or down (1). Its tools go with it. */
export function moveCheck(checks: CheckEntry[], index: number, by: -1 | 1): CheckEntry[] {
  const moved = [...checks];
  [moved[index], moved[index + by]] = [moved[index + by], moved[index]];
  return moved;
}

/** The numbers of the checks with no command. Such a check would pass without checking anything. */
export const emptyChecks = (checks: CheckEntry[]) => checks.flatMap((check, index) => check.command.trim() ? [] : [index + 1]);
