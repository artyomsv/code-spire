import { useState } from 'react';
import * as api from './workPolicyApi';
import { hasHidden, targetsOf } from './RepositoryMoveList';
import { behind, usersOf } from './profileVersions';
import { unreadReason, type ProfileUsage } from './useProfileUsers';

/** What the operator fills in. The number of the version and the identity of a new profile are not theirs to choose. */
export interface ProfileDraft { name: string; precedence: number; modes: api.Profile['modes']; limits: api.Limits }

interface VersionSave {
  profiles: api.Profile[];
  /** The version the new one starts from; undefined for a new profile. */
  existing: api.Profile | undefined;
  usage: ProfileUsage;
  saved: (result: api.VersionResult) => void;
  /** The save failed: read the profiles and policies again, so the list shows what is stored now. */
  refused: () => void;
}

/** Why a retry of `version` will be refused, or null. The numbers may have gaps, so only an exact match "exists". */
function takenNotice(existing: api.Profile | undefined, versions: number[], version: number): string | null {
  if (!existing || Math.max(...versions) < version) return null;
  const what = versions.includes(version) ? `v${version} exists now.` : `A version newer than v${version} exists now.`;
  return `${what} Close this panel to see it before you create another version.`;
}

/** Saving one version: its number, which repositories move to it, and what a refusal leaves for the next try. */
export function useVersionSave({ profiles, existing, usage, saved, refused }: VersionSave) {
  const [wantsMove, setWantsMove] = useState(true), [isExpanded, setExpanded] = useState(false);
  const [attempted, setAttempted] = useState<number>();
  const [busy, setBusy] = useState(false), [error, setError] = useState('');
  const versions = existing ? profiles.filter(profile => profile.id === existing.id).map(profile => profile.version) : [];
  // A retry keeps the number of the first try. When that save did reach the server, or somebody else took the number,
  // the server refuses it; counting on from the re-read profiles would create one more version instead.
  const version = attempted ?? Math.max(0, ...versions) + 1;
  const users = existing ? behind(usersOf(existing.id, usage.repositories ?? [], usage.policies), version) : [];
  const unread = unreadReason(usage), isReading = !!existing && usage.pending, isMoving = wantsMove && !unread;

  async function submit(draft: ProfileDraft) {
    setBusy(true); setError(''); setAttempted(version);
    // Saved as a version only: the re-read after a refusal must not tick the box again by itself.
    if (existing && unread) setWantsMove(false);
    try {
      const profile: api.Profile = { ...draft, id: existing?.id ?? crypto.randomUUID(), version };
      saved(existing ? await api.createVersion(profile, isMoving ? targetsOf(users) : []) : { profile: await api.saveProfile(profile), moved: [] });
    } catch (failure) { setError(failure instanceof Error ? failure.message : String(failure)); refused(); } finally { setBusy(false); }
  }
  return {
    busy, error, submit, taken: takenNotice(existing, versions, version),
    // Nothing moves that the operator was not shown, so a folded list must be opened first.
    isBlocked: isReading || (isMoving && hasHidden(users, isExpanded)),
    move: { users, version, isReading, unread, checked: isMoving, onChange: setWantsMove, isExpanded, onExpand: setExpanded },
    /** Another base profile: its own number, and its own list to look through. */
    restart: () => { setAttempted(undefined); setExpanded(false); },
  };
}
