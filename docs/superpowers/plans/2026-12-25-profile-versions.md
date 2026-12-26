# Profile Versions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Keep profile lists short as versions grow, and move repositories to a new version in the step that creates it.

**Architecture:** A new server bean, `WorkProfileVersions`, creates a version and moves named repositories in one
transaction, on top of `WorkPolicyRegistry`. The dashboard groups versions by profile through one pure module,
`profileVersions.ts`, which the Profiles page, the version panel and the Factory tab share.

**Tech Stack:** Java 25, Quarkus, JDBC, PostgreSQL; React, TypeScript, React Query, vitest.

**Spec:** `docs/superpowers/specs/2026-12-25-profile-versions-design.md`

## Global Constraints

- Never run a build, test, lint or type check on this host (no gradle, npm test, vitest, tsc, eslint). CI runs them. Read code with care instead.
- Do not commit, push or stash. The main session does that.
- No migration. `POST /api/work-policy/profiles` and `PUT /api/work-policy/repositories/{id}` keep their contract.
- Test data is self-labelled: `TEST-` names and ids.
- UI: lucide icons, never emoji; controls in `SettingField`; create and edit in `SidePanel`; no new `<form>`; cache writes through `liveCache.ts`.
- Do not write the product name in new user-visible text. Java uses 4 spaces, everything else 2.
- Issue references use `owner/repo#N`.

## Review Focus

1. A repository uses two versions at once (ceiling v2, label v3): one line "v2, v3 → v4", and both pins move.
2. A second operator changed a repository after the panel opened: the save is refused whole, the panel stays open with its values, and the list is read again.
3. A repository's policy cannot be read: the box is off and disabled, the repository is named, and saving without a move still works.
4. A double request, or a move to a version that is no longer the newest: refused, nothing changed.
5. A Factory tab form opened on an older pin and saved for another reason: the older pin stays.

---

### Task 1: Server — create a version and move repositories

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkProfileVersions.java`
- Modify: `WorkPolicyResource.java`, `WorkPolicyRegistry.java` (same package; only visibility or a small shared helper)
- Test: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/work/WorkProfileVersionsTest.java`; `security/OperatorAuthTest.java` when it lists endpoints that need the new ones
- Docs: `docs/factory/AUTONOMY.md` (near Rule 1), `docs/UNVERIFIED.md`, `changelog.d/changed-profile-versions.md`, one short bullet in the root `CLAUDE.md` Status section

**Interfaces (produces):**
```java
public record Target(UUID repositoryId, long revision) {}
public record Creation(WorkPolicy.Profile profile, List<Target> repositories) {}
public record Move(long version, List<Target> repositories) {}
public record Moved(UUID repositoryId, WorkPolicyRegistry.Policy policy) {}
public record Result(WorkPolicy.Profile profile, List<Moved> moved) {}
@Transactional public Result create(Creation creation)
@Transactional public Result move(UUID profileId, Move move)
```
- `POST /api/work-policy/profiles/versions`, body `Creation`, answers 201 `Result`
- `POST /api/work-policy/profiles/{id}/moves`, body `Move`, answers 200 `Result`
- `IllegalArgumentException` becomes 400 with its message, as in the resource today.

Rules:
- `repositories` null or empty in `create`: only the version is created. Null or empty in `move`: refused. A null target or id, or a repeated id: refused.
- Lock order: `repository` rows sorted by id `FOR UPDATE`, then each policy through `get(c, id, true)`, then the `autonomy_profile` row `FOR UPDATE`.
- A policy revision that differs: `Policy changed; reload it`.
- The target version must exist and be the newest of the profile: `A newer version of this profile exists; reload it`.
- A named repository with no pin on an older version of the profile: refused, so an answer never claims a move that did not happen.
- Move only pins with this profile id and a lower version, in `work_repository_policy` and `work_label_mapping`. Revision goes up by one per repository, also when only a label moved.

- [ ] Write the tests: ceiling and labels move and the revision goes up by one; another profile's pins stay; a repository with mixed versions moves whole; one stale revision among two repositories leaves no version and no move; an unnamed repository stays; a target that is not the newest is refused; an unused repository and a repeated id are refused; `create` with no repositories leaves pins (parity with `aNewVersionLeavesTheExistingMappingPinned`); HTTP 201, 200 and 400.
- [ ] Implement the bean and the two endpoints.
- [ ] Write the docs and the changelog fragment (rules in `changelog.d/README.md`).

### Task 2: Dashboard — shared module, Profiles page, version panel, Factory tab

**Files:**
- Create in `spire-ui/src/components/work-items/`: `profileVersions.ts`, `useProfileUsers.ts`, `RepositoryMoveList.tsx`, `ProfileRows.tsx`, `MoveProfilePanel.tsx`
- Modify: `WorkPolicies.tsx`, `WorkPolicyEditors.tsx`, `workPolicyApi.ts`, `policyInput.ts`, `repositories/factory/PolicySteps.tsx`, `index.css`, `spire-ui/docs/WIDGETS.md`
- Test: `profileVersions.test.ts`, `RepositoryMoveList.test.tsx`, `WorkPolicies.test.tsx`, `WorkPolicies.move.test.tsx`, `repositories/factory/PolicySteps.test.tsx`, and existing Factory tests whose expectations change

**Interfaces:**
- Consumes Task 1's endpoints. `workPolicyApi.ts` gains:
```ts
export interface MoveTarget { repositoryId: string; revision: number }
export interface VersionResult { profile: Profile; moved: { repositoryId: string; policy: Policy }[] }
export const createVersion: (profile: Profile, repositories: MoveTarget[]) => Promise<VersionResult>;
export const moveToVersion: (id: string, version: number, repositories: MoveTarget[]) => Promise<VersionResult>;
```
- `profileVersions.ts` (pure):
```ts
export interface ProfileGroup { current: Profile; older: Profile[] }                // older: newest first
export interface PinnedUse { version: number; ceiling: boolean; labels: string[] }
export interface ProfileUser { repositoryId: string; repository: string; revision: number; uses: PinnedUse[] }
export function groupProfiles(profiles: Profile[]): ProfileGroup[];                 // in the server's precedence order
export function usersOf(profileId: string, repositories: Repository[], policies: Record<string, Policy>): ProfileUser[];
export function behind(users: ProfileUser[], version: number): ProfileUser[];       // any use below `version`
export function pickable(profiles: Profile[], saved?: string): { value: string; label: string }[];
```
  `pickable` gives the newest version of each profile as `suggest v3`, plus the saved older pin as `suggest v2 (older)` next to its profile.
- `useProfileUsers()` reads the repositories and each policy under today's keys and returns the policies, whether a read is pending, and the names of repositories whose read failed.

Behaviour:
- Profiles page: one table row per profile; an expand button with `aria-expanded` when older versions exist; expanded rows show the older versions with who uses them and "New version". The page-wide history button goes. A user behind the newest version reads "still on v2" and the row then has "Move to v3", which opens `MoveProfilePanel`.
- `RepositoryMoveList` is one compact line per repository: name, `ceiling · spire:assisted`, `v2, v3 → v4`; heading "2 repositories will change"; more than 5 shows 5 and "Show all 12". Below it: "Open approvals in these repositories must be answered again, and a build that waits to start can be refused."
- `ProfileEditor` shows a checkbox "Use v4 in the repositories that use this profile", on by default, when an existing profile is the base and a repository uses it. The list renders only while the box is on. Off: "The repositories stay on their current versions."
- Saving is disabled while policies are being read. A failed policy read disables and clears the box and names the repositories; saving then creates the version only.
- An existing base saves through `createVersion`; a new profile still through `saveProfile`.
- After success: put the profile and every returned policy into the cache with `writeLive`/`updateLive`; the notice names the version and how many repositories moved. After a refusal: keep the panel and its values, show the server's words, re-read `policyKeys.all`.
- "Base profile" uses `pickable` with the version the panel was opened from.
- Factory tab: the ceiling and label selects use `pickable`. `MappingRow` gains `saved?: string`, set by `rowsOf`, so a row keeps its older pin after the operator tries another option. `policyInput` still accepts any existing version.

- [ ] Write the tests: each function above; every Review Focus line that concerns the UI; the list shown with the box on and hidden with it off; the exact targets sent; 6 repositories collapsed and expanded; no box for a new or unused profile; "Move to v3"; Factory selects with one option per profile and a kept older pin.
- [ ] Implement, keep files small, update `WIDGETS.md`.

### Task 3: Review and repair

- [ ] Three independent reviews: server, UI, spec and tests (including tests CI would fail to compile). One verifier per batch refutes them. One agent repairs what stands.
- [ ] The main session reads the diff and commits. CI runs after the operator allows a push.
