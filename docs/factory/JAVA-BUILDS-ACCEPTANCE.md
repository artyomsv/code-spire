# Java builds and land: acceptance record

This record holds the live proof of two tickets: a build that compiles and tests Java in its agent image
(artyomsv/code-spire#634, ADR-032 amended 2026-12-24), and a land that closes the reviewer's threads and names what blocks it
(artyomsv/code-spire#655, ADR-048 amended 2026-12-24).

The checks ran on 2026-12-24. All times are UTC.

## What was the same in both parts

- **The stack:** the dev stack on the operator's machine, on Docker (Windows, amd64), with the services built from master `10a4eff0`,
  on a copy of the dev database.
- **The run worker, the publisher, the proxies and the agent** were the images that CI built. Nothing of them was built by hand.
- **The model:** Codex `gpt-6-astra` at `medium`, paid with a subscription seat.
- **The approvals** were given through the dashboard's API, not with clicks in a browser. One was a comment on the GitHub ticket (part 2).

## Part 1: this repository compiles and tests itself in a run

The repository artyomsv/code-spire was built with the agent image `java25` (`spire-agent-codex-java25`), a list of nine hosts, 8 GiB and 4 CPUs,
and one check command: `./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m testFast`. The ticket is a real one,
artyomsv/code-spire#742: seven copies of a helper in the `spire-arch` tests become one.

| | First build | Last build |
|---|---|---|
| Run worker | `sha-2540f1d` | `sha-04d1bda` |
| Started from | `10a4eff0` | `04d1bda6` |
| Processes and threads allowed | 512 | 4096 (`SPIRE_RUN_AGENT_MAX_TASKS`) |
| The agent | compiled, `:spire-arch:test` passed | built the change |
| The check `testFast` | **failed** after 5 min 3 s | **passed**; the verify phase took 6 min 10 s |
| End | stopped by the operator | artyomsv/code-spire#745, opened at 19:00 |
| Cost on the seat | 0 (list price 549,266 millicents) | 0 (list price 491,815 millicents) |

A build between the two was cancelled by hand: it had started from the old commit, see below.

**What the first build found.** Both faults are repaired by artyomsv/code-spire#743.

1. **Too few threads.** Every container had a limit of 512 processes and threads. Gradle with its test JVMs went over it:
   `unable to create native thread`. By hand in the same image, `testFast` needed 555 at its peak.
2. **A test that asked the run's proxy.** `CheckedAddressesTest` let its HTTP client use the proxy of the JVM. The run worker gives a
   check that proxy in `JAVA_TOOL_OPTIONS`, so the test spoke to the run's proxy and failed. The image alone does not set it.

**What was seen besides.**

- **The hosts.** The Sites list of the last run shows `github.com`, `release-assets.githubusercontent.com`, `plugins.gradle.org`,
  `plugins-artifacts.gradle.org`, `repo.maven.apache.org` and `services.gradle.org` as opened, and only `forge.invalid`, a name from a test, as
  refused. `downloads.gradle.org`, `objects.githubusercontent.com` and `repo1.maven.org` were listed and not asked for. The model proxy opened
  `chatgpt.com` only.
- **The memory.** The largest use seen in a container of the last run was 3.2 GiB of 8 GiB, read every few seconds.
- **A ticket keeps its old start.** **Re-admit under current policy** reuses the prepared task with its old base commit. The
  cancelled build showed this. When a ticket waits for a repair on the base branch, press **Prepare again from the ticket** before its plan is
  approved. That is for a copied ticket, as here. For a ticket whose specification the factory writes, tick **Regenerate specification and
  plan** when you re-admit it (not tried here).

## Part 2: a land that closes the threads and names what blocks it

The repository was artyomsv/spire-test, with a ruleset made for this test on a branch of its own.

| Check | What was seen |
|---|---|
| Ticket to an approved review | artyomsv/spire-test#268 became pull request artyomsv/spire-test#270. The review approved it with two open MINOR threads. |
| The gate names the threads | The land decision listed both. |
| The approval closes them | The reviewer's account replied on both threads and resolved them. |
| A rule that blocks | With a rule for two approvals the land was handed over as `land_blocked`, with the cause `MISSING_APPROVAL`, 1 of 2. |
| The way on | The rule was taken away and **Retry land** opened a new gate. The pull request was merged at 15:33:26, its branch was deleted and the ticket got its comment. |

A comment in the pull request by a person suspended the item (`human_takeover`), as designed. After **Resume** it asked for the plan again and
built again as a new pull request.

**A command on the ticket** (artyomsv/code-spire#621, artyomsv/code-spire#614) ran in the same test: `/approve` alone, written more than 30
seconds after the decision opened, started the build in 5 seconds. A comment with other text did not suspend the item and answered nothing.

## What this record does not prove

- A build in this image on Kubernetes or on arm64, and Maven in it.
- A `/fix` in this image, and a specification and a plan written by the factory for a repository that uses it.
- 4 GiB of memory for this repository: both builds had 8 GiB.
- Any other rule that blocks a merge, a GitHub App as the reviewer, two orchestrators in one land, and Stop land while it writes.
- A refused command with its reply, `/reject`, and any ticket command on GitLab or Jira.
