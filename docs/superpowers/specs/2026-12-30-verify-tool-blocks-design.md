# Tools and a library cache for each check

Status: approved by the operator on 2026-12-30, with the pictures in `verify-tool-blocks/`. The clickable mock is made with
`node build.mjs <spire-ui/src/index.css> <this folder> <out.html>`.

"Block" is one image layer that holds one tool version, or the libraries of one repository.

## Why

Verify runs every check command in the agent image of the build (`HeldUnitSuccessors.verifyUnit`). The default agent image holds Node
and git. One more image, `spire-agent-codex-java25`, adds JDK 25. A repository that needs another JDK, Maven without a wrapper, GraalVM,
Kotlin, or another Node or Yarn gets `tool_missing`, or it declares no checks and verify proves nothing. Each check also downloads
every library again.

A check does not need the agent: it holds no credential and no model key. So its image can be separate from the agent image.

## Goals

- In the build setup a person writes check commands and picks the tools of **each** command.
- The app makes the image for a list of tools when it is missing, and uses it again when it is there.
- Images are small and made for one purpose. There is no image with all tools.
- Libraries of a repository are not downloaded again for every check.
- "Passed" stays honest: code that an agent wrote cannot change the libraries or tools that a **later verify** reads. Inside one verify the
  checks share the work tree, as today, so `yarn install` and `yarn test` can be two checks.

**Not in this version:** custom images (see "Room for custom images"); tools for the agent itself; packages of the operating system;
GraalVM `native-image` (it needs a C compiler); services beside a check, such as a database; tools detected from the repository.

**Must not happen:**

- One image that holds everything, by default or by growth.
- A library or an image of one repository that reaches a check of another.
- A check that gets a registry login, or can read one.
- A check that runs in another image than the approved one because its own could not be made.

## Approaches

**How a missing image is made**

| Approach | Trade-off |
|---|---|
| A. Stack ready-made blocks | No build runs, so it is quick and needs no builder. Each block must be published first. |
| B. Generate a Dockerfile and build it | It can install almost anything. It needs a build service; rootless BuildKit in a pod asks for unconfined seccomp and AppArmor profiles, which the run namespace does not allow today. |

**Selected by the operator:** A.

**How the libraries are kept**

| Approach | Trade-off |
|---|---|
| 1. A cache block, filled from the target branch | Checks cannot change it, and a node keeps it like any layer. A library that is new in a ticket downloads until the merge. |
| 2. One read-write disk for each repository | New libraries stay at once. Agent-written code can put a false library there, and a `ReadWriteOnce` disk makes builds of one repository wait. |

**Selected by the operator:** 1. It keeps the rule of ADR-032 that no cache is shared between repositories.

## What a person sees

**Repositories → Factory → How it builds.** The text area "Check commands" becomes a list:

```text
Checks                                             run in order; the first failure stops the rest
1  [./mvnw -B test                        ]  Tools: [JDK 21 x] [+ add]              [up] [down] [x]
2  [yarn install && yarn test             ]  Tools: [Node 22 x] [Yarn 4 x] [+ add]  [up] [down] [x]
[+ Add a check]

Library cache   filled 2 h ago from main · 412 MB        [Fill again] [Delete]
```

- The picker groups tools (Java, Node, Kotlin) and lists exact versions.
- A second tool of one kind, such as two JDKs, is refused in words. Maven without a JDK is refused too.
- A check with no tools runs in the agent image of the build, as today. An existing setup changes nothing.
- The library cache is on when a check has tools that can cache. A switch turns it off.

**Settings → Image registries** is a new page with its own entry in the left menu: address, path prefix, user name, secret, **Test**. Exactly one registry is selected as the
place where the app saves images. A saved secret is never shown again.

**The plan decision and the verify step** name the tools beside each command. The verify step also says whether a library cache was used.

## The tools

- A block is a published image layer that writes only below `/opt/spire/tools/<tool>/<version>`. All blocks fit one small base image: Debian
  slim (glibc) with `sh`, `git`, `curl`, `unzip` and CA certificates, user 1001, no agent and no harness.
- A block declares its kind, version, `PATH` entries, environment, what it requires, its library folder, and the dependency files that
  decide its cache (for example `pom.xml` or `package-lock.json`).
- The catalog is one file in this repository, with the digest of each block. It ships with a release, so a release says exactly which
  bytes a tool name means.
- CI builds the blocks for amd64 and arm64, runs each tool once, scans and signs them. The recipes carry each tool's licence.
- First set: JDK 17, 21 and 25 (Temurin), GraalVM Community as a JDK, Maven 3.9, Gradle 8 and 9, the Kotlin compiler, Node 22 and 24,
  npm, Yarn and pnpm. The builder picks the exact versions and leaves out a tool whose licence does not allow it.
- A version that a stored setup names stays in the catalog. One with a security fault is marked, not removed without a word.

A repository's own wrapper (`./mvnw`, `./gradlew`) still works and needs only a JDK block.

## Making an image

1. The orchestrator sorts the tools of a check and takes a hash of the format version, the base digest and, for each block, its
   image by digest, its `PATH` entries and its environment. That hash is the image's name, so the same tools give the same image for every repository.
2. The run worker looks for the image. When it is there, it is used.
3. When it is missing, the worker writes a new image that points to the existing layers. No container and no command runs.
   - **Kubernetes:** the worker copies the missing layers to the selected registry over its HTTPS API and uploads the image there. A
     registry is required, because each node must be able to pull. A worker reports in a new typed field whether it needs one. When a
     working worker needs one and none is selected, a setup with tools is refused at save, with the way to repair it. When no worker is up,
     the save is allowed with a warning, and a check without a registry ends as `check_image_unavailable`.
   - **Docker:** the worker loads the image into its own daemon. A registry is optional there.
4. Checks run it by digest, never by a tag.

Two workers may make the same image at once: both write the same bytes, so the second changes nothing.

When an image cannot be made or pulled, the result is `UNVERIFIED` with the new reason `check_image_unavailable`. A person may accept it like
`tool_missing`. The checks never fall back to the agent image. The making of an image counts in the verify time limit.

## The library cache

**One cache block for each repository.** It is the last layer on the tool image, so a check image is base + tools + libraries. All checks of
the repository share it. Every block's library folder points below `/opt/spire/cache`.

**Filling it** is a run of its own:

1. A trusted container clones the head of the target branch. It holds the forge credential and runs no repository code.
2. The check commands run on that clone, in order, in their tool images, with the internet setting of the repository. They hold no
   credential. All of them run, whatever the exit codes are, because the libraries are the only result.
3. A trusted container packs only the library folders that the blocks declare. It follows no link, takes only plain files and folders,
   and stops at a size limit (2 GiB by default, a deployment setting). It holds the registry login and runs no repository code.

The three steps run one after the other, as prepare and checks do today, and no step has the login of another.

A fill has the repository's verify time limit. A fill that runs over the time or the size saves nothing, because a stopped download can leave
half a file. For a slow test suite there is an optional field, **Command that fills the cache**, for example
`mvn -B dependency:go-offline`. It has its own tool picker and runs in place of the check commands.

A fill needs the internet. When the repository's setting is Off, or when there is no setting on Kubernetes, no fill is queued and the page
says why. A fill never gets wider access than the checks.

**When it is filled.** Verify's prepare step already has the clone, so it reports the head commit of the target branch and a hash of
the dependency files there. When no cache has this hash, the check runs at once with the newest cache there is, or with none, and a fill of
exactly that commit is queued behind it. So the fill always gives the hash that was asked for. A change of
the tools or the commands queues one too. A fill has the lowest rank in `FactoryOrder`, takes a normal build slot, and at most one waits or
runs for a repository. A failed fill is tried again after a wait, at most three times for one hash; the setup page names the reason.

**What a check may do with it.** A check can write into its library folder. The change is in that container only and is gone when it ends.
So a library that is new in a ticket downloads in each check until the ticket is merged and the cache is filled again.

**Private libraries.** A cache block can hold private code. A new package can become public by itself: GHCR does this when it is linked to a public
repository. So before the first save the worker uploads an empty test image under the same name and reads it without a login. When that read
works, or gives no clear refusal, no cache is saved and the page says why. The read is repeated before each later save.

**Docker without a registry.** The images and the cache are in the daemon of that host. With more than one Docker host the cache needs a
registry; without one it is off and the page says so. The tools still work: each host makes its own images.

**Clean-up.** The newest two cache blocks of a repository are kept, and any that a waiting or running check names. Others are deleted.
Some registries refuse a deletion over the API: then the page says so and names the images.

## Registry logins

- They live in the orchestrator's database, encrypted, with an AAD that binds a secret to its row, column and address, as
  `BuildStoreCipher` does. There is no environment variable for them.
- They travel to the run worker sealed inside the command, as a build store does, and are never kept in a stored command.
- On Kubernetes a pull uses a pull Secret made for that one pod and deleted with it. The kubelet reads it; no container mounts it.
- `SPIRE_RUN_REGISTRY_*` stays as it is, for the agent and publisher images.
- Addresses are HTTPS only and go through the address guard at each connect. No address, login or registry answer is in a log line.
- The table allows several registries from the start, although this version selects one: custom images need logins for others.

## What is bound to an approval

The tools of each check become a part of `WorkPreparation` and of its hash, so an approval covers them. They are hashed only when set, as
`toolchain` is, and **not** under a new binding version: a version above `STEPS_BINDING` would change how plan steps are read. The bound
value is the digest of the base and of each block, with the `PATH` and environment they need, not only the names. A preparation without tools
hashes as before, so no open decision changes. A release that rebuilds a block changes only tickets prepared later: an approved ticket runs the
bytes that were approved. So published blocks are never deleted.

Which cache a check used is not bound: it is recorded on the verify result.

A changed setup changes only tickets prepared later, as today. `/fix` has no verify step and does not change.

## Room for custom images

A check points to an **image source**. This version has two: the agent image, and tool blocks. A later one is "this image, with this
registry login". Nothing after the resolution (pull, pull Secret, policies, results) may ask which source it was. A custom image is then safe for
the factory's credentials, because a check has none; that removes the reason why ADR-032 refuses a typed image for an agent.

No screen, field or half-built branch for custom images ships now.

## Limits that stay

- The agent still works in its own image. On a repository without a matching agent image it writes code that it cannot compile, and verify
  finds the fault afterwards. Tools for the agent are a follow-up; the blocks are made so that they can be stacked on an agent image too.
- A cache comes from code that was merged. Bad code on the target branch can put a bad library in it. That code already runs in every check.
- Tests of the repository on the target branch can take long, and a fill runs them all unless the fill command is set.
- Blocks come from the public registry of this project. A closed network, and a mirror with its own login, belong to the custom image work.

## Order of the work

1. **Trial, thrown away.** Stack JDK 21 and Maven by hand, run a real Maven repository in it on Docker and on local kind, with and without a
   cache block. Measure the times and the sizes, on a node that has the layers and on one that must pull them. Come back to the operator with the
   numbers. When stacking does not work, everything stops. When the cache saves less than 30% of the check's time on a node that has the
   layers, only part 3 stops.
2. **Tools.** Blocks, catalog, registry card, image making on both runtimes, the setup form, the binding. This is useful alone.
3. **Cache.** The fill run, its trigger, its clean-up, the setup line.

Each part is one pull request or more, with its tests, a changelog fragment and its docs: ADR-032 and ADR-046 amended,
`SECURITY.md`, `UNVERIFIED.md`, `deploy/README.md`, `CLAUDE.md`. Live tests run on the local stack and local kind only.

## Done when

- A Maven repository on JDK 21 and a Yarn repository on Node 22 each pass and fail a check for the right reason, on Docker and on local kind.
- A second repository with the same tools uses the same image, and nothing is made again.
- A second check with an unchanged `pom.xml` downloads no library that the cache holds.
- A check that writes a false library into its folder does not change what the next check reads. A test proves it.
- A check container has no login in its environment, its files or its mounts. A test proves it on both runtimes.

## Left to the builder

Table and class names, the format of the catalog file, the way layers are loaded into Docker, how Gradle is told to use its library
folder, exact versions, retry times, and the words of refusals.
