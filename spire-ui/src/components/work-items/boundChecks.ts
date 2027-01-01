import { shownTools, type CheckWithTools } from '../repositories/factory/checks/toolRules';
import type { Preparation } from './workPreparationApi';

interface Bound {
  preparation?: Pick<Preparation, 'verifyCommands' | 'checkImages'> | null;
  /** The short names of the bound tools, by id. Absent from an older server. */
  toolNames?: Record<string, string> | null;
}

/** The checks that a preparation bound, each with the tools of its image. A later change of the build setup is not in it. */
export function boundChecks({ preparation, toolNames }: Bound): CheckWithTools[] {
  return (preparation?.verifyCommands ?? []).map((command, index) => ({
    command, tools: shownTools(preparation?.checkImages?.[index]?.blocks.map(block => block.id) ?? [], toolNames) }));
}
