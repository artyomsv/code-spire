import { useState } from 'react';
import type { ProfileUser } from './profileVersions';

/** What a move list says: the version it moves to, and where each repository uses the profile now. */
const contentOf = (users: ProfileUser[], version: number) => JSON.stringify([version, users.map(({ repositoryId, uses }) => [repositoryId, uses])]);

/**
 * Whether the operator opened this very list. A re-read that adds a repository, or changes what moves, folds it again:
 * having seen the old list is not having seen the new one.
 */
export function useExpandedList(users: ProfileUser[], version: number) {
  const [opened, setOpened] = useState<string>();
  const content = contentOf(users, version);
  return { isExpanded: opened === content, onExpand: (isExpanded: boolean) => setOpened(isExpanded ? content : undefined) };
}
