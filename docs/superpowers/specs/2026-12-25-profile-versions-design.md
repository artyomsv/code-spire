# Profile versions: grouped history, moving repositories, a short picker

Status: approved by the operator on 2026-12-25.

## Why

Profiles gain versions, and each version makes three screens worse:

1. "Show superseded versions" on Settings → Profiles lists every old version of every profile.
2. After a new version, the operator opens each repository's Factory tab and changes each pin by hand.
3. The ceiling and label selects on the Factory tab list every version of every profile.

## Goals

- The length of each list follows the number of profiles, not the number of versions.
- One action creates a version and moves the repositories that use the profile to it.
- The operator sees which repositories change before saving.

## Non-goals

- Deleting or archiving versions. A version stays immutable, because work items refer to it.
- Changing what a move does to work in progress (see "Effect on work in progress").

## Anti-goal

A repository's rights must never change without the operator having seen that repository in the list.

## Approaches

| Approach | Trade-off |
|---|---|
| **Checkbox when a version is saved (chosen: the operator's own proposal)** | Pins stay explicit; a repository can be held back |
| Repositories always follow the newest version | No upkeep, but one edit changes rights everywhere and nothing can be held back |
| The dashboard saves the version, then each repository | No server change, but a failure part way leaves some repositories moved |

## Design

### 1. Profiles page

One row per profile, for its newest version. The row expands to that profile's own older versions. The page-wide
"Show superseded versions" button is removed.

- "Used by" names every repository that uses any version of the profile. One on an older version reads "still on v2".
- When a repository is on an older version, the row offers "Move to v3". It opens the same compact list as section 2, to confirm.
- An older version shows which repositories use it and keeps "New version", which starts from that version.

### 2. The new version panel

```
[x] Use v4 in the repositories that use this profile
    2 repositories will change
    artyomsv/code-spire   ceiling · spire:assisted   v3 → v4
    stukans/monorepo      ceiling · spire:assisted   v2 → v4
```

- The checkbox is on by default. The list shows only while it is on (operator, 2026-12-25).
- One line per repository: name, where the profile is used, and the version change. Above 5 repositories the list shows
  the first 5 and "Show all 12", and nothing can be confirmed until all are shown. Two repositories with the same path
  on different forges show their forge address too, and the kind of forge when that is the same.
- Any older version is moved, not only the one before.
- Off, the panel says that the repositories stay on their versions.
- With no repository using the profile, there is no checkbox. A new profile has none either.
- While a repository's policy is being read, or when its read failed, the box cannot be used and the panel says why.
  An incomplete list must not look complete.

### 3. Factory tab

The ceiling select and the label selects list each profile once, at its newest version. A pin on an older version stays
in its own select as "assisted v2 (older)", so opening and saving the form never changes it silently. Other older
versions are not offered. To go back, create a new version from the old one.

### 4. Server

- Creating a version accepts an optional list of repositories to move, each with the policy revision the operator saw.
  A second operation moves repositories to an existing newest version, for "Move to v3".
- One transaction covers the version and all moves. A revision that differs refuses everything with the existing
  "Policy changed; reload it".
- Only pins of this profile change, in the ceiling and in the labels. Each moved policy's revision goes up by one, once.
- Repositories are locked in id order, before their policies, as `WorkPolicyRegistry.save` does.
- A repository that is not in the request is never moved. If it started to use the profile meanwhile, it shows as "still on v3".
- Admin only, as the resource is today. No migration.

## Effect on work in progress

The same as changing a pin by hand today, for every moved repository:

- An open approval must be answered again (`policy_changed_requires_new_decision`).
- A build waiting to start can be refused (`policy_changed_before_dispatch`).
- An admitted item never gains rights: its admitted modes and limits still bound it.

The panel says this in one sentence below the list.

## Checks

- Server: a move changes ceiling and labels of the named repositories only; other profiles' pins stay; one stale revision
  leaves no version and no move; a repository not named stays.
- UI: grouping, the compact list with the box on and off, more than 5 repositories, a failed policy read, and an older pin
  that survives a save.
- CI runs the tests. Then a live check on the local dev stack.

## Left to the builder

Component split, endpoint names, exact wording. `docs/factory/AUTONOMY.md`, `docs/UNVERIFIED.md` and a changelog
fragment are part of the change.
