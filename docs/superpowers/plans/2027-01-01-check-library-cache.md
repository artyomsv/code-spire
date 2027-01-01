# Library cache for checks: Implementation Plan (part 3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

> **Status, 2027-01-01: parked. Build nothing from this plan.** Only Task 1, the trial, was done. The operator decides later whether a cache is built. Read the trial record (`docs/superpowers/specs/2027-01-01-check-library-cache-trial.md`) first: its part "What must change in the plan" corrects Tasks 2, 3 and 5, the size limit and risk 9, and is not worked into the text below.

**Goal:** Each repository gets one cache block with its libraries, filled from the target branch, so a check does not download every library again.

**Architecture:** A fill is a run of its own on the build lane: a trusted container clones the target branch, the check commands run on it with one shared cache disk, and a trusted container packs that disk into one image layer and saves it in the selected registry. A check image is then base + tools + that layer. The orchestrator keeps the caches and the fills in tables of its own, starts a fill when a verify reports dependency files that no cache has, and gives each check the newest cache of its repository. A cache is never bound to an approval, and a check never fails because of one.

**Tech Stack:** Java 25, Quarkus 3.38.3, Gradle Kotlin DSL, Postgres and Flyway, OCI distribution API over Apache HttpClient 5 (`spire-image-store`), JGit, docker-java, fabric8, React with React Query, Helm.

**Spec:** `docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md`, section "The library cache" and every other line about the cache, with the pictures and the mock source in `docs/superpowers/specs/verify-tool-blocks/`. The trial numbers are in `docs/superpowers/specs/2026-12-30-verify-tool-blocks-trial.md`.

**What was there before:** parts 1 and 2 (`docs/superpowers/plans/2026-12-30-verify-tool-blocks.md`), merged with artyomsv/code-spire#848, artyomsv/code-spire#853 and artyomsv/code-spire#854.

## Global Constraints

- **No build, test or lint runs on this host.** Push, then read the checks over REST and `gh run view <id> --log-failed`. Image builds for a live trial are allowed, with at most 4 cores.
- Where a step says "CI is green", the named test must be in the log of that run. Prove each guard once: break the production line on the branch, read that exactly this test fails, and restore the line.
- Live tests run on the local stack and on local kind only, never on `spired.dev`.
- **A check never fails because of a cache.** No cache, a cache that is gone, and a cache image that does not come all end in a check that ran without one.
- **A container that ran repository code never has a login:** not the forge credential, not the registry login, in its environment, files or mounts. The three steps of a fill run one after the other, and no step has the login of another.
- **A cache of one repository never reaches a check of another.** The registry name of a cache comes from `LibraryCache.registryName(repositoryId)` and from nowhere else.
- A fill that failed, ran over its time or its size, or was stopped half way saves nothing.
- Which cache a check used is recorded on the verify result. It is **not** a part of `WorkPreparation.binding()`.
- A fill never gets wider internet access than the checks. Internet Off: no fill is queued.
- Library folders are below `/opt/spire/cache`; the user is 1001; a cache layer holds the entry `opt/spire/cache` owned by 1001 (trial, point 1).
- Registry addresses are HTTPS only and are checked at each connect. No address, login, signed name or registry answer goes into a log line or an exception. There is no environment variable for a registry login.
- Published blocks are never deleted. A cache block is not a published block: the clean-up deletes it.
- Reasons, exact text: `fill_timed_out`, `fill_too_large`, `fill_prepare_failed`, `fill_image_unavailable`, `fill_could_not_run`, `fill_silent`, `cache_place_public`, `cache_place_unclear`, `cache_place_refused`, `no_internet`.
- lucide icons only. No new user-visible use of "Code Spire". No sign of AI authorship in commits. Name issues and pull requests as `owner/repo#N`, with no closing keyword.
- Wire records: add a component through a wither that names every component once, keep the older constructors, expect `ContractSchemaSnapshotTest` to change.
- Migrations start at V225 in the orchestrator and V17 in the run worker (master at `adb2b5045` ends at V224 and V16). Look at `origin/master` before each push and take the next free number.
- Each pull request has a changelog fragment and its docs in the same commit as the change. Each task ends in this order: commit, push, read CI, repair.

## Review Focus

1. **The cache folder holds a link, a named pipe, a device or a setuid file after the commands.** The pack takes plain files and folders only, follows no link, and writes fixed owner and modes. (Task 3)
2. **Somebody deletes a cache in the registry by hand while a check waits.** The check runs without a cache; the reason is never `check_image_unavailable`. (Task 7)
3. **A run worker of an older version gets a fill during an upgrade.** It dead-letters the command. The fill ends `fill_silent`, is tried at most three times, and no check waits for it. (Tasks 9 and 10)
4. **A person changes the tools, turns the switch off or deletes the cache while a fill runs.** The result of that fill is dropped and its block is deleted. (Task 11)
5. **A repository with no dependency file, or with thousands of them.** The hash of no file is a fixed value, so one fill runs and not one for each verify. (Task 8)

## What this plan settles

| Question | Answer | Reason |
|---|---|---|
| Which process fills | The run worker, on a command `FillCache` from the orchestrator | Only the worker makes units and has the registry login in memory |
| As what kind of run | A kind of its own, `CACHE_FILL`: no agent, no held build, no work item | A verify needs a held build, and a fill has none |
| Slot | One build slot (`BuildLaneWork`), last rank in `FactoryOrder` | The design; a fill must never go before a check or a build |
| Time limit | The repository's verify time limit, for all three steps and the upload together | The design; so `LongestWork` does not grow |
| Drain | The drain waits for a fill (`WorkInHand`) | It is shorter than a check may be, and a cut fill is wasted work |
| A stop of the worker | The fill is left; its result is never sent; the next worker removes what is left | As a check that is cut |
| A stop by a person | None in this version. A fill that nobody wants ends in its own time and its result is dropped | **Decision 6** |
| Two workers | The worker's row `cache_fill` is claimed before the ack; a second delivery runs nothing | As a check |
| A dead worker | The orchestrator ends the fill at `limit + 15 minutes` (`fill_silent`). A worker of the same place removes the unit when the owner is silent | As `WorkVerifyDeadline` and `WorkVerifyStore.takeOver` |
| What starts a fill | A verify result whose dependency files no cache has; a save that changes the tools or commands; **Fill now**; a retry | The design |
| Files out of the container | The commands write to a disk of the fill, mounted at `/opt/spire/cache`. After they ended, a pack container of the publisher image mounts it read-only | Only the pack has the login, and it runs no repository code |
| A failed fill can never be used | A check only gets a row of `library_cache` in state `ready`. That row is written only from a result `SAVED`, whose block the pack read back by its digest | One door |
| Key of a cache | `recipe` (repository, commands, their images) and `dependencies` (paths and git blob ids of the dependency files at one commit) | A change of either asks for other libraries |
| Too old | No `ready` row for this `recipe` and `dependencies`, or that row is older than 14 days | **Decision 4** |
| Environment of each tool | The table in Task 2 | Measured on 2026-12-31 for writing; Task 1 measures reading |
| A check's own copy | The cache is an image layer. A write goes to the container's own layer and ends with the container | The trial; no tool needs a special setting |
| Size limit | 2 GiB of files, a run worker setting. Over it the pack stops and saves nothing | The design |
| Clean-up | The newest two `ready` caches of a repository stay, and each one that an open check names | The design |
| Repository boundary | One registry repository for each code repository: `spire-cache-<repository id>`. The claim of a check reads caches by the repository of its item only | Rights and visibility are per registry repository |
| Not public | The worker and the pack each write a tiny image under that name and read it with no login, before each save. Only a 401 or 403 lets the save go on | The design |
| Screens | The box of the approved mock, with four new states that need a picture (Task 12) | The mock has five states; the code has nine |
| Cache gone | The check runs without it, and the result says so | Global constraint |
| Old and new versions | A fill goes only to a worker that says it fills. An old worker ignores `cache` on a check. Every step is off until the setting of Task 11 is on | See "Upgrade and rollback" |

## Files

| Place | Responsibility |
|---|---|
| `spire-check-tools` `LibraryCache` | Folders, dependency files, left-out names, the registry name and the recipe hash |
| `spire-image-store` `CacheLayer`, `CacheBlocks`, `StrangerRead` | Pack a folder into one layer; save, find and delete a cache block; the read without a login |
| `spire-publisher` `CachePrepareMain`, `CachePackMain`, `DependencyFiles` | The two trusted steps of a fill, and the dependency hash (also used by `VerifyPrepareMain`) |
| `spire-runtime` `FillUnitSpec`, `FillRun` | What a fill is for a runtime, and what it saw |
| `spire-runtime-docker` `DockerFillUnits`; `spire-runtime-k8s` `FillUnits`, `FillPods` | The fill on each arm |
| `spire-contract` `work/CacheBlock`, `work/CacheBasis`, `work/CacheUse`, `work/FillStep`, `work/CacheFillResult` | What travels |
| `spire-run-worker` `CacheFillWorker`, `CacheFillStore`, `FillUnitBuilder`, `UnsentFills` | Claims, runs and reports a fill |
| `spire-orchestrator` package `librarycache` | Caches, wants, fills, the dispatcher, the deadline, the clean-up, the API |
| `spire-ui` `components/repositories/factory/checks/CacheBox.tsx`, `cacheWords.ts` | The box and its words |

**Pull requests.** Each one is useful or harmless alone, and master stays releasable after each.

| PR | Tasks | Alone it is |
|---|---|---|
| 1 | 1 | A record of a trial. No product code |
| 2 | 2, 3, 4 | Harmless: code that nobody calls, and one repair of the Image registries page |
| 3 | 5, 6 | Harmless: a runtime call that nobody makes |
| 4 | 7, 8 | Harmless: checks read a cache, and no cache exists yet |
| 5 | 9, 10, 11 | Harmless: fills work, behind a setting that is off |
| 6 | 12, 13 | Useful: the screens, the setting on, the live proof |
| 7 | 14 | Useful: the cache on a Docker host with no registry (the operator chose it) |

---

### Task 1: Trial on a local cluster (thrown away)

It proves the riskiest assumption: **one disk, shared by check containers of different images, becomes one layer that every tool reads and may write over.** The trial of part 1 proved this for Maven only, with a layer made by hand from one container.

**Files:** everything in the scratchpad. Only the record is kept: `docs/superpowers/specs/2027-01-01-check-library-cache-trial.md`.

- [ ] **Step 1: The shared disk on kind.** One claim, one pod under `restricted` security, user 1001, init containers from two different tool images. Each mounts the claim twice with `subPath`: `work` at `/workspace`, `cache` at `/opt/spire/cache`. A first pod in the publisher image makes both folders. Success: both tools write, and the second sees what the first wrote.
- [ ] **Step 2: The shared disk on Docker.** Two named volumes in the same places. Success: the empty cache volume belongs to 1001 at its first mount, with no step that changes the owner.
- [ ] **Step 3: Pack and use.** A second pod mounts `cache` read-only, writes one gzip layer (`tar --sort=name --mtime=@0 --owner=1001 --group=1001 --numeric-owner`, with the entry `opt/spire/cache`), and uploads it to a local `registry:3` as a one-layer image. Stack base + tools + cache with the script of the first trial. Run the checks again from that image.
- [ ] **Step 4: One real project for each tool,** each at one pinned commit, read from the vendor's or the project's page on the day: Maven with `./mvnw`, Gradle with `./gradlew`, npm (`npm ci`), Yarn 4, pnpm. For each: the count of downloads with and without the cache, and five runs of each case, median and range. Try `MAVEN_USER_HOME=/opt/spire/cache/maven-wrapper` for the Maven wrapper (Ruling 13 of part 2).
- [ ] **Step 5: The own copy.** Check 1 writes a false file over a library in `/opt/spire/cache`. Check 2, a new container of the same image, reads the true bytes (compare SHA-256).
- [ ] **Step 6: Bad content.** Put a link to `/etc/passwd`, a named pipe and a setuid file into the cache disk. Write down what GNU tar does with each; Task 3 must refuse all three in Java.
- [ ] **Step 7: Size.** Make a cache of about 2 GiB. Measure the pack, the upload, the kubelet's pull, and whether the pull ends inside `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` (300 s).
- [ ] **Step 7b: Docker with no registry (Task 14).** Keep the packed layer on a volume of the host, load base + tools + that layer into the daemon as an archive, and run one check from it. Measure the load.
- [ ] **Step 8: Write the record** with the commits, the commands and the raw times. Remove every container, image, volume and cluster that this task made.
- [ ] **Step 9: Stop and report to the operator.** When step 1, 3 or 5 fails, the plan stops. A tool that saves less than 30% of its check's time on a node that has the layers gets no folder in Task 2; say which. Go on only after the operator's answer.

### Task 2: The folders and the keys

**Files:**
- Create: `spire-check-tools/src/main/java/dev/codespire/checktools/LibraryCache.java`
- Create: `spire-contract/src/main/java/dev/codespire/contract/work/{CacheBlock,CacheBasis,CacheUse,FillStep}.java`
- Modify (only when Task 1 shows that `MAVEN_USER_HOME` works): `deploy/tools/base/Dockerfile`, `deploy/tools/tools.json` (base `build` 2), `deploy/tools/README.md`, `check-tools.yaml` after the publish
- Test: `LibraryCacheTest`, `CacheBlockTest`

**Interfaces — Produces:**

```java
// spire-check-tools
final class LibraryCache {
    static final int FORMAT = 1;
    static final String ROOT = "/opt/spire/cache";
    record Folder(String name, Set<ToolKind> kinds, List<String> dependencyFiles, List<String> leftOut) {}
    static List<Folder> folders();
    static List<Folder> of(Collection<ToolKind> kinds);        // empty = these tools cannot cache
    static String registryName(UUID repositoryId);             // "spire-cache-" + repositoryId
    static String recipe(UUID repositoryId, List<FillStep> steps);   // 64 hex
}
// spire-contract
record FillStep(String command, CheckImage image) {}
record CacheBlock(UUID id, String image /* …/spire-cache-<id>@sha256:… */, String layer, String diffId, long size) {}  // toString: id only
record CacheBasis(String commit, String dependencies) {}       // what a prepare step saw; 64 hex
record CacheUse(UUID cache, State state) { enum State { USED, GONE } }
```

The folders. "Proof" says what is known today; Task 1 measures the rest. Read each vendor page again on the day of the work.

| Folder | Kinds | Variable in the base | Proof that the tool writes there | Dependency files | Left out of the pack |
|---|---|---|---|---|---|
| `maven` | JDK, MAVEN | `MAVEN_ARGS` and `MAVEN_OPTS` with `-Dmaven.repo.local` | Measured 2026-12-31 on 3.6.3, 3.8.9, 3.9.16 (`deploy/tools/README.md`) | `pom.xml`, `.mvn/extensions.xml`, `.mvn/wrapper/maven-wrapper.properties` | `*.lastUpdated`, `_remote.repositories` |
| `maven-wrapper` | JDK | `MAVEN_USER_HOME` (new, Question 2) | Not measured: Task 1, step 4 | the same | none |
| `gradle` | JDK, GRADLE | `GRADLE_USER_HOME` | Measured 2026-12-31; Gradle's guide on copying the cache | `*.gradle`, `*.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle.lockfile`, `gradle/wrapper/gradle-wrapper.properties` | `*.lock`, `gc.properties`, `daemon`, `.tmp` |
| `npm` | NODE | `npm_config_cache` | Measured 2026-12-31 | `package-lock.json`, `npm-shrinkwrap.json` | `_logs` |
| `yarn` | YARN | `YARN_GLOBAL_FOLDER` | Measured 2026-12-31; only while the repository keeps Yarn's default `enableGlobalCache` | `yarn.lock`, `.yarnrc.yml` | none |
| `pnpm` | PNPM | `npm_config_store_dir`, `pnpm_config_store_dir` | Measured 2026-12-31 on pnpm 10 and 11 | `pnpm-lock.yaml`, `pnpm-workspace.yaml` | none |

A JDK block has the Maven and Gradle folders, because `./mvnw` and `./gradlew` need only a JDK. Kotlin has none.

- [ ] **Step 1: Write the tests.**

```java
@Test void aJdkAloneCachesForBothWrappers();                 // of(JDK) has maven, maven-wrapper, gradle
@Test void kotlinAloneCannotCache();                         // of(KOTLIN) is empty
@Test void theRecipeChangesWithACommandAnImageOrTheirOrder();
@Test void theRecipeOfAnotherRepositoryIsAnother();          // same steps, other id
@Test void theRegistryNameHoldsTheRepositoryIdAndNothingElse();
@Test void aCacheBlockPrintsNoAddress();                     // toString has the id only
```

- [ ] **Step 2: Implement.** `recipe` is SHA-256 over `cache-v` + `FORMAT`, the repository id and, for each step in order, its command and `image.key()`; each part has its length in front, as `CheckImage.key()` does. Take out every folder that Task 1 found useless.
- [ ] **Step 3 (when Task 1 shows that it works): the base.** Add `MAVEN_USER_HOME=/opt/spire/cache/maven-wrapper` and any variable that Task 1 proved necessary. Raise the `build` of the base. Publish `base` with the workflow `tools`, which the operator allows; put the printed catalog in. Say in `docs/HISTORY.md` that tickets prepared later get new image names.
- [ ] **Step 4: Push; CI is green.** Commit `Name the library folders of each tool`.

### Task 3: Pack a folder into a layer, and keep cache blocks

**Files:**
- Create: `spire-image-store/src/main/java/dev/codespire/imagestore/{CacheLayer,CacheBlocks,StrangerRead}.java`
- Modify: `ImageStore` (`compose` with a cache, `save` into a named repository), `ImageComposer`, `RegistryRepository` (an anonymous read that reports the status), `ImageStoreFault` (`PUBLIC_PLACE`, `UNCLEAR_PLACE`)
- Test: `CacheLayerTest`, `CacheBlocksTest`, `StrangerReadTest`, `ComposeWithCacheTest`, one case in `ImageStoreRegistryIT`

**Interfaces:**
- Consumes: `LibraryCache.Folder`, `CacheBlock`.
- Produces:

```java
final class CacheLayer {
    record Limits(long maxBytes, List<String> leftOut) {}
    record Written(String layer, String diffId, long size, long files) {}
    /** @throws ImageStoreException TOO_LARGE when the plain files are more than maxBytes */
    static Written write(Path root, List<String> folders, Limits limits, OutputStream gzip);
}
// on ImageStore
ComposedImage compose(CheckImage image, CacheBlock cache);           // the cache is the last layer of every platform
String save(ComposedImage image, RegistryLogin login, String repository, BooleanSupplier mayContinue);
CacheBlocks caches();
final class CacheBlocks {
    void requireClosed(RegistryLogin login, String repository);       // throws PUBLIC_PLACE or UNCLEAR_PLACE
    String save(RegistryLogin login, String repository, Path layer, CacheLayer.Written written);   // the image by digest
    boolean has(RegistryLogin login, CacheBlock block);
    Removal remove(RegistryLogin login, CacheBlock block);            // REMOVED, GONE, REFUSED
}
```

- [ ] **Step 1: Write the layer tests.**

```java
@Test void theSameTreeGivesTheSameBytesTwice();
@Test void theLayerHoldsTheCacheFolderItselfOwnedBy1001();   // entry opt/spire/cache, uid 1001, gid 1001, mode 0755
@Test void aLinkIsNotFollowedAndNotWritten();                // a link to a file outside, and one to a folder
@Test void aPipeASocketAndADeviceAreLeftOut();
@Test void aSetuidFileLosesTheBit();                         // modes are 0644, or 0755 when the owner may execute
@Test void aLeftOutNameIsNotInTheLayer();                    // gradle/caches/modules-2/modules-2.lock
@Test void oneByteOverTheLimitWritesNoWholeLayer();          // TOO_LARGE
@Test void aFolderThatIsMissingIsNoFault();                  // a repository with npm only has no maven folder
@Test void anEmptyTreeGivesNoFiles();                        // files == 0; the caller saves nothing
```

- [ ] **Step 2: Implement `CacheLayer`.** `Files.walkFileTree` without `FOLLOW_LINKS`, names sorted, time 0, owner 1001, through the module's `TarWriter`. The gzip header holds no time and no name. Refuse a name that `TarWriter` cannot write whole.
- [ ] **Step 3: Write the block tests.**

```java
@Test void aReadWithoutALoginThatWorksIsAPublicPlace();      // 200 -> PUBLIC_PLACE
@Test void onlyA401OrA403IsClosed();                         // 404, 429, 500, a timeout -> UNCLEAR_PLACE
@Test void theReadAsksForATokenWithoutALoginFirst();         // a Bearer challenge: a token with no credentials, then one more read
@Test void theProbeIsRemovedAfterwards();                    // as RegistryProbe does
@Test void aSavedBlockIsReadBackByItsDigest();               // a registry that kept other bytes: REFUSED_WRITE, no block
@Test void aBlockThatIsGoneIsNotThere();                     // has() false on 404; true only when manifest and layer answer
@Test void aRegistryThatRefusesADeletionIsRefusedAndNoFault();
@Test void theCacheIsTheLastLayerAndChangesNoPathOrVariable();
@Test void theImageWithACacheHasAnotherKeyThanTheOneWithout();
```

- [ ] **Step 4: Implement.** A cache block is a one-layer image, as a tool block is. `requireClosed` writes a `ProbeImage` under the cache's own name and reads its manifest with no `Authorization`. The composed key with a cache is SHA-256 over the image key and the layer digest; its tag is the first 40 characters.
- [ ] **Step 5: Push; CI is green.** Commit `Pack library folders into a cache block`.

### Task 4: The two trusted programs, and one repair

**Files:**
- Create: `spire-publisher/src/main/java/dev/codespire/publisher/{CachePrepareMain,CachePackMain,DependencyFiles}.java`, launch scripts `spire-cache-prepare` and `spire-cache-pack`
- Modify: `spire-publisher/build.gradle.kts` (depends on `spire-image-store`), `VerifyPrepareMain` and `OutcomeWriter` (the prepared line also names `dependencies`)
- Modify: `ImageRegistryResource` (`PUT /{id}/selected?revision=`), `spire-ui/src/components/image-registries/` (sends the revision that was shown)
- Test: `CachePrepareMainTest`, `CachePackMainTest`, `DependencyFilesTest`, one case in `ImageRegistryResourceTest` and in the page's test

**Interfaces — Produces:**

```text
spire-cache-prepare   env: SPIRE_REMOTE_URI, SPIRE_CLONE_USERNAME, SPIRE_CLONE_SECRET, SPIRE_FILL_BRANCH,
                           SPIRE_FILL_COMMIT (optional), SPIRE_DEPENDENCY_FILES, SPIRE_FILL_DIR
                      makes $SPIRE_FILL_DIR/work (the clone, its remote removed) and $SPIRE_FILL_DIR/cache (empty)
                      prints: prepared {"head":"<commit>","dependencies":"<64 hex>"}      exit 0, 1, 2 as VerifyPrepareMain
spire-cache-pack      env: SPIRE_CACHE_DIR, SPIRE_CACHE_FOLDERS, SPIRE_CACHE_LEFT_OUT, SPIRE_CACHE_MAX_BYTES,
                           SPIRE_CACHE_REPOSITORY, SPIRE_REGISTRY_HOST, _PATH, _USERNAME, _SECRET
                      prints: packed {"image":"…@sha256:…","layer":"sha256:…","diffId":"sha256:…","size":N,"files":N}
                      or:     not_packed {"reason":"fill_too_large"|"cache_place_public"|"cache_place_unclear"|"cache_place_refused"|"empty"}
DependencyFiles.hash(Repository git, String commit, List<String> patterns) -> String
```

- [ ] **Step 1: Write the tests.**

```java
@Test void theHashIsOverPathsAndBlobIdsInPathOrder();
@Test void noMatchingFileGivesTheHashOfAnEmptyList();        // a fixed value, the same for every repository
@Test void aPatternWithAFolderMatchesAtAnyDepth();           // sub/.mvn/wrapper/maven-wrapper.properties
@Test void aChangedTestFileChangesNothing();
@Test void prepareRunsNoHookAndNoFilterOfTheRepository();    // as VerifyPrepareMain's test
@Test void prepareOfANamedCommitChecksOutThatCommit();       // and of none, the head of the branch
@Test void packWritesTheLayerTwiceAndSendsTheSecond();       // first pass: digest and size only; no file on a disk
@Test void packAsksWhetherThePlaceIsClosedBeforeItSends();   // PUBLIC_PLACE -> not_packed cache_place_public, nothing uploaded
@Test void packPrintsNoLoginAndNoAddress();
@Test void verifyPrepareNamesTheDependenciesOfItsBase();
@Test void aStaleRevisionOfSaveImagesHereIs409();
```

- [ ] **Step 2: Implement.** The hash walks the tree of the commit with JGit and never reads a blob. The pack mounts the cache read-only, so two passes give the same bytes; when the registry refuses the digest of the second, nothing is saved. Both programs hide their secrets as `OutcomeWriter` does.
- [ ] **Step 3: The repair** that the final review of part 2 parked: "Save images here" sends no revision. A cache can hold private code, so a click on an old page must not move the place.
- [ ] **Step 4: Push; CI is green.** Commit `Add the trusted steps of a cache fill`, with the fragment `fixed-image-registry-select-revision.md`.

### Task 5: A fill in the runtime contract and on Docker

**Files:**
- Create: `spire-runtime/src/main/java/dev/codespire/runtime/{FillUnitSpec,FillRun}.java`; modify `RunRuntime`, `LaneWork` (`CACHE_FILL`)
- Create: `spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DockerFillUnits.java`; modify `DockerRunRuntime`
- Test: `FillUnitSpecTest`, `DockerFillUnitsIT` (holds the Docker lock)

**Interfaces — Produces:**

```java
record FillUnitSpec(UUID fillId, ContainerSpec prepare, List<ContainerSpec> steps, ContainerSpec pack, FillLimits limits,
                    CheckInternet internet, ImagePull pull) {
    static final String DISK = "fill";           // one disk: work and cache are folders of it
    static final String WORK_PATH = "/workspace";
}
record FillLimits(long memoryBytes, long nanoCpus, long diskBytes, Duration timeout) {}
record FillRun(Step ended, String head, String dependencies, String packed /* the pack's line, or null */, boolean timedOut) {
    enum Step { NOT_STARTED, PREPARE_FAILED, NO_ROOM, NO_IMAGE, STEPS_CUT, PACK_FAILED, PACKED }
}
// RunRuntime
default FillRun fillCache(FillUnitSpec spec, BooleanSupplier mayContinue) { throw new UnsupportedOperationException(); }
default void removeFill(UUID fillId) {}
default List<UUID> fillsHere() { return List.of(); }
```

- [ ] **Step 1: Write the spec tests.**

```java
@Test void aStepMountsTheWorkAndTheCacheOfTheFillAndNothingElse();
@Test void aStepWithAVariableThatCouldHoldACredentialIsRefused();   // the name rule of VerifyUnitSpec
@Test void thePackMountsTheCacheReadOnlyAndNoWork();
@Test void thePrepareMountsTheDiskWritableAndNothingElse();
@Test void toStringNamesNoImageAndNoLogin();
```

- [ ] **Step 2: Write the Docker test,** with a stand-in registry and stand-in tool images.

```java
@Test void everyStepRunsWhateverTheExitCodes();              // step 1 exits 1, step 2 still writes its file
@Test void theSecondStepSeesTheLibrariesOfTheFirst();
@Test void noStepHasTheForgeCredentialOrTheRegistryLogin();  // env, mounts, a search of / for the TEST secrets
@Test void thePackStartsOnlyAfterTheLastStepIsGone();
@Test void aTimeLimitInAStepPacksNothing();                  // STEPS_CUT, timedOut, no pack container was made
@Test void aStopBetweenTwoStepsPacksNothing();               // mayContinue false
@Test void nothingOfTheFillIsLeftAfterwards();               // containers, volumes, network, proxy; also after a failure
@Test void internetOffIsRefusedBeforeAnyContainer();
```

- [ ] **Step 3: Implement.** A step is `/bin/sh -c '/bin/sh -c "$0"; exit 0' <command>`, so every step ends with 0. Reuse the verify arm's steps for the network, the proxy, the image pull and the tails; do not copy them. Every object has the label `dev.codespire.fillId`. The internet setting works as for checks (`CheckInternet`); `CLOSED` is refused.
- [ ] **Step 4: Push; CI is green.** Commit `Run a cache fill on Docker`.

### Task 6: A fill on Kubernetes

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/{FillUnits,FillPods,FillNames}.java`; modify `KubernetesRunRuntime`, `UnitPolicies`, `KubernetesRuntimeConfig` (`registry` peer), `VerifySecrets`-like list for a fill
- Modify: `deploy/helm/spire/values.yaml` (`runWorker.runs.egress.registry`, `runWorker.runs.cache.maxSize`), `templates/_run-quota.tpl`, `files/unit-sizes.yaml` (`fillDiskMi`), `tests/render.sh`, `deploy/README.md`
- Test: `FillPodsTest`, `FillUnitsTest`, `ChartUnitSizesTest`, one case in the kind job (`FillOnKindIT`)

**Interfaces — Consumes:** `FillUnitSpec`, `FillRun` (Task 5).

- [ ] **Step 1: Write the tests.**

```java
@Test void aFillIsOneAnchorOneClaimAndThreePodsOneAfterTheOther();
@Test void theStepsPodIsMadeOnlyAfterThePrepareSecretIsGone();
@Test void thePackPodIsMadeOnlyAfterTheStepsPodIsGone();
@Test void theStepsPodNamesNoSecretButThePullSecret();       // and no container mounts that one
@Test void thePackPolicyOpensDnsAndTheRegistryOnly();        // public 443, or the chart's registry peer
@Test void theStepsPolicyIsThatOfChecks();                   // DNS only, or the web proxy of this fill
@Test void noInternetSettingIsRefusedBeforeAnyObject();      // FillRun NOT_STARTED; the worker answers no_internet
@Test void everySecretOfAFillIsInTheListThatRemovesThem();
@Test void aFillThatIsTakenOverLeavesNothing();              // delete the anchor: the cluster removes the rest
@Test void theQuotaCountsTheDiskOfOneFillForEachSlot();      // render.sh
```

- [ ] **Step 2: Implement.** The anchor is a ConfigMap `fill-<digest>`, the owner of the claim, the pods, the Secrets and the policies. The claim is `RunUnitBuilder.DISK_BYTES` plus the size limit. The prepare pod mounts the claim whole; the steps pod mounts it with `subPath` `work` and `cache`; the pack pod mounts `cache` read-only. Each pod has the seal as its first init container, as every pod of a unit. The worker's Role must not grow.
- [ ] **Step 3: Push; CI is green**, the kind job on kube-router and on Cilium included. Commit `Run a cache fill on Kubernetes`.

### Task 7: A check reads a cache

**Files:**
- Create: `V225__library_cache.sql`; `spire-orchestrator/.../librarycache/{LibraryCaches,CacheForCheck}.java`
- Modify: `RunCommand.VerifyWork` (`cache`), `WorkVerification` (`cache`, `basis`), `WorkVerifyDispatcher.claim`, `WorkVerifyStore.withoutLogins`, `CheckImages`, `HeldChecks`, `VerifyOutcomes`, `DockerCheckImages`
- Test: `CacheForCheckTest`, `CheckImagesCacheTest`, `HeldChecksCacheTest`, `WorkVerifyDispatcherCacheTest`, the contract snapshot

**Interfaces:**
- Consumes: `ImageStore.compose(image, cache)`, `CacheBlocks.has`, `CacheBlock`, `CacheUse`.
- Produces:

```sql
library_cache(id uuid pk, repository_id uuid, registry_id uuid, recipe text, dependencies text, asked text, commit_sha text,
              branch text, image text, layer text, diff_id text, size_bytes bigint, files bigint, state text, filled_at timestamptz,
              state_at timestamptz)          -- state: ready, deleting, deleted, undeletable
work_verify_effect.cache_id uuid             -- the cache that this check names; null = none
```

```java
Optional<CacheBlock> CacheForCheck.newest(Connection c, UUID repositoryId);   // ready, in the selected registry; locks the row FOR SHARE
VerifyWork.withCache(CacheBlock cache);  WorkVerification.withCache(CacheUse use);
```

- [ ] **Step 1: Write the tests.**

```java
@Test void aCheckGetsTheNewestReadyCacheOfItsOwnRepository();
@Test void aCheckNeverGetsACacheOfAnotherRepository();       // two repositories, one cache: the other gets none
@Test void aCacheInAnotherRegistryThanTheSelectedOneIsNotGiven();
@Test void aCheckWithoutToolsGetsNoCache();
@Test void aCacheThatIsBeingDeletedIsNotGiven();
@Test void theImageOfACheckWithACacheIsSavedUnderTheCacheName();    // spire-cache-<id>, never spire-check
@Test void aCacheThatIsGoneGivesTheImageWithoutIt();         // has() false: plain image, CacheUse GONE, a warn line
@Test void aCacheImageThatDoesNotComeIsTriedOnceWithoutTheCache();  // imageUnavailable, time left: remove, run again, GONE
@Test void aRegistryFaultWhileTheCacheIsAskedForGivesTheImageWithoutIt();   // never check_image_unavailable for the cache
@Test void theResultNamesTheCacheThatWasUsed();
@Test void anOlderWorkerIgnoresTheCacheAndTheCheckStillRuns();   // the JSON of v0.9.4 reads a command with cache
@Test void theStoredCommandHasNoRegistryAndKeepsTheCache();
```

- [ ] **Step 2: Implement.** The claim of a check with tools picks the cache in its own transaction and writes `cache_id`. In `CheckImages`, every failure on the way to the image with a cache falls back to the image without it; only a failure of that plain image is `NoCheckImages`. On Docker, after a verify with a cache, remove the local images of this cache name that are not the present one; a removal that fails is a log line.
- [ ] **Step 3: Push; CI is green.** Commit `Give a check the library cache of its repository`.

### Task 8: A verify says which libraries it needs

**Files:**
- Modify: `VerifyRun` (`dependencies`), both arms' read of the prepared line, `HeldUnitSuccessors.prepareEnvironment` (`SPIRE_DEPENDENCY_FILES`), `RunCommand.VerifyWork` (`dependencyFiles`), `VerifyOutcomes`, `WorkVerifyDispatcher.commandFor`
- Test: `VerifyBasisTest`, one case in each arm's verify test, the contract snapshot

**Interfaces — Produces:** `WorkVerification.basis()` = `CacheBasis(build's base commit, hash)`; null from an older worker, and when the checks have no tools that can cache.

- [ ] **Step 1: Write the tests.**

```java
@Test void aPreparedVerifyReportsTheDependenciesOfItsBaseCommit();
@Test void aVerifyThatDidNotPrepareReportsNoBasis();
@Test void aCheckWithoutCachingToolsAsksForNoHash();         // no SPIRE_DEPENDENCY_FILES, no basis
@Test void aResultWithoutABasisFromAnOlderWorkerIsRead();
```

- [ ] **Step 2: Implement.** The orchestrator puts the dependency files of the check's tool kinds into the command. Nothing reads the basis yet.
- [ ] **Step 3: Push; CI is green.** Commit `Report the dependency files a verify saw`.

### Task 9: The fill in the run worker

**Files:**
- Create: `spire-run-worker/.../{CacheFillWorker,CacheFillStore,FillUnitBuilder,UnsentFills}.java`, `V17__cache_fill.sql`
- Create: `spire-contract/.../work/CacheFillResult.java`; modify `RunCommand` (`FillCache`), `RunVerification` (`RunCacheFilled`), `RunWorkerStatus` (`cacheFills`)
- Modify: `RunDispatcher` (routes the command), `RunWorkerStatusReporter`, `WorkInHand`, `LongestWork`, `LiveSecrets`, `docs/factory/RUN-TOPOLOGY.md` (the table of what a worker can owe)
- Test: `CacheFillWorkerTest`, `CacheFillStoreTest`, `FillUnitBuilderTest`, `LongestWorkTest`, the contract snapshot

**Interfaces — Produces:**

```java
record RunCommand.FillCache(UUID fillId, UUID repositoryId, String remoteUri, String branch, String commit /* null = the head */,
        String scmCredential, List<FillStep> steps, List<String> folders, List<String> leftOut, List<String> dependencyFiles,
        long limitSeconds, AgentInternet internet, SealedImageRegistry registry, Instant expiresAt)   // runId() = "fill-" + fillId
record CacheFillResult(Outcome outcome, String reason, CacheBasis basis, CacheBlock block, long files, long seconds) {
    enum Outcome { SAVED, EMPTY, FAILED, SKIPPED }
}
record RunVerification.RunCacheFilled(String runId, UUID fillId, CacheFillResult result)
// RunWorkerStatus.cacheFills: Boolean; null from an older worker, which must never get a fill
```

- [ ] **Step 1: Read how the orchestrator's consumer of `cs.run-verifications` treats a type it does not know,** and write the test `aVerificationOfAnUnknownTypeIsDeadLetteredAndTheNextOneIsRead`. When it stalls instead, repair the consumer in this task.
- [ ] **Step 2: Write the tests.**

```java
@Test void aSecondDeliveryRunsNothing();                     // the claim commits before the ack
@Test void aStoppingOrDrainingWorkerLeavesTheCommandUnacked();
@Test void aFillHoldsOneBuildSlotFromTheClaimToTheResult();
@Test void aFillPastItsEndIsNotBegun();                      // expiresAt
@Test void thePlaceIsAskedBeforeAnyUnit();                   // PUBLIC_PLACE: SKIPPED cache_place_public, fillCache never called
@Test void theImagesOfTheStepsComeFirstAndTheirTimeIsTakenFromTheLimit();
@Test void anImageThatCannotBeMadeIsFillImageUnavailable();
@Test void aTimeLimitAnywhereSavesNothing();                 // FAILED fill_timed_out, block null
@Test void noSettingOnAnArmThatNeedsOneIsSkippedAsNoInternet();
@Test void aPackedLineOfAnotherRepositoryNameIsRefused();    // the image must be below registryName(repositoryId)
@Test void aWorkerThatStopsReportsNothingAndKeepsItsRow();
@Test void theResultIsStoredBeforeItIsSent();                // UnsentFills sends it after a restart
@Test void theUnitOfADeadOwnerIsRemovedByAWorkerOfTheSamePlace();   // and never by a Docker worker of another host
@Test void theStoredCommandHasNoRegistryAndNoForgeCredential();
@Test void theLongestWorkDoesNotGrow();                      // a fill is inside the budget of a build
```

- [ ] **Step 3: Implement.** The size limit is the worker's setting `spire.run.check-cache.max-bytes` (`SPIRE_RUN_CHECK_CACHE_MAX_BYTES`, default 2 GiB; the chart sets it from `runWorker.runs.cache.maxSize`). Order in the worker: `WorkInHand.enter`, claim, ack, `requireClosed`, `CheckImages` for the steps (no cache in them), `fillCache`, store the result, send, `removeFill`. Ask `isAbandoned` after each blocking wait (`WorkerStopped`). Register the forge credential and the registry login in `LiveSecrets` before their first use. `cacheFills` is true when the arm takes `LaneWork.CACHE_FILL` and the worker makes tool images.
- [ ] **Step 4: Push; CI is green.** Commit `Fill a library cache in the run worker`.

### Task 10: Fills in the queue

**Files:**
- Create: `V226__library_cache_fill.sql`; `librarycache/{CacheFills,CacheFillDispatcher,CacheFillDeadline,CacheFillResults}.java`
- Modify: `FactoryOrder.Kind` (`CACHE_FILL`, last), `FactoryQueue.isSent`, `FactoryQueueRows`, `SlotRows`, `SlotNeeds` (`fills`), `FactorySlots`, `RunWorkers`, `FactoryQueueView`, the drain query of `docs/HISTORY.md` ("Upgrading from v0.4.0") and `FactoryDrainQueryIT`
- Test: `FactoryOrderFillTest`, `CacheFillDispatcherTest`, `CacheFillDeadlineIT`, `SlotCountFillTest`, `FactoryQueueViewFillTest`

**Interfaces — Produces:**

```sql
library_cache_fill(id uuid pk, repository_id uuid, recipe text, asked text, commit_sha text, state text, reason text, created_at,
                   sent_at, expires_at, dispatched_to text, dispatched_partition int, ended_at)
                   -- state: pending, uncertain, sent, saved, empty, failed, skipped, dropped
unique index on (repository_id) where state in ('pending','uncertain','sent')
run_worker.fills_caches boolean              -- null = an older worker
```

- [ ] **Step 1: Write the tests.**

```java
@Test void aFillGoesAfterEveryCheckBuildAndDraftOfTheSameAge();
@Test void aFillThatWaitedLongMovesUpLikeAnyRow();
@Test void aSecondOpenFillOfOneRepositoryCannotBeWritten();
@Test void aFillIsNeverSentToAWorkerThatDoesNotSayItFills();   // waits; the rows behind it go on
@Test void anOpenFillCountsOneSlotAndASavedOneCountsNone();
@Test void aSilentFillIsEndedAtItsLimitPlusFifteenMinutesAndGivesItsSlotBack();
@Test void aResultForAFillThatIsEndedChangesNothing();       // a second delivery too
@Test void twoOrchestratorsSendOneFillOnce();
@Test void theLineOfWorkItemsShowsNoRowWithoutAnItem();      // the counts include the fill; the item rows do not
@Test void theCommandCarriesTheSealedRegistryAndIsNeverStoredWithIt();
```

- [ ] **Step 2: Implement.** The dispatcher makes the clone data as `RunResource` does for a manual run: the repository's address and the reader's credential, sealed for `"fill-" + fillId`. The steps are the setup's fill command when it is set, else the check commands that have caching tools, each with its image from `CheckTools.images`. Before this task, find every reader of `FactoryOrder.Pending.workItemId` and decide each one for a row without an item.
- [ ] **Step 3: Push; CI is green.** Commit `Send cache fills through the factory queue`.

### Task 11: What starts a fill, and what removes a cache

**Files:**
- Create: `V227__library_cache_setup.sql`; `librarycache/{CacheWants,CacheRetries,CacheCleanUp,LibraryCacheResource,LibraryCacheSetting}.java`
- Modify: `BuildDefaults` (`Defaults`, `Input`: `libraryCache`, `fillCommand`, `fillTools`), `WorkVerifyResults` (gives the basis to `CacheWants`), `CacheFillResults`
- Test: `CacheWantsTest`, `CacheRetriesTest`, `CacheCleanUpIT`, `LibraryCacheResourceTest`, `BuildDefaultsCacheTest`

**Interfaces — Produces:**

```sql
repository_build_defaults: library_cache boolean NOT NULL DEFAULT true, cache_fill_command text, cache_fill_tools jsonb NOT NULL DEFAULT '[]'
library_cache_want(repository_id uuid pk, recipe text, asked text, commit_sha text, wanted_at, tries int, retry_after, reason text, reason_at)
```

```text
GET    /api/repositories/{id}/library-cache    -> {state, reason, branch, commit, filledAt, sizeBytes, tries, retryAt, notDeleted: [names]}
POST   /api/repositories/{id}/library-cache/fill     spire-admin; asks for the head of the branch and sets tries to 0
DELETE /api/repositories/{id}/library-cache          spire-admin; every cache of the repository goes, a running fill is dropped
state: READY | FILLING | WAITING | NONE | OFF | NO_INTERNET | NEEDS_REGISTRY | NO_WORKER | NOT_SAVED | FAILED
setting: spire.check-cache.mode = off | on  (SPIRE_CHECK_LIBRARY_CACHE; off in this pull request)
         spire.check-cache.max-age = 14d
```

- [ ] **Step 1: Write the tests.**

```java
@Test void aVerifyWithDependenciesThatNoCacheHasAsksForAFillOfItsCommit();
@Test void aVerifyWhoseDependenciesACacheHasAsksForNothing();
@Test void aCacheOlderThanTheMaximumAgeIsAskedForAgain();
@Test void theFillOfAnAskedCommitEndsTheWantWhateverHashItReports();   // no fill after fill
@Test void aSaveThatChangesACommandOrAToolAsksForTheHead();
@Test void aSaveThatChangesNothingOfTheRecipeAsksForNothing();
@Test void internetOffAsksForNothingAndTheStateSaysWhy();
@Test void noUsableRegistryAsksForNothingAndTheStateSaysWhy();
@Test void aFailedFillIsTriedAgainAfterTenMinutesAndAfterOneHourAndThenNoMore();   // three tries for one recipe and hash
@Test void aSkippedFillIsNotTriedAgainUntilTheSetupOrThePlaceChanges();   // cache_place_public
@Test void fillNowSetsTheTriesToZero();
@Test void aResultOfAnotherRecipeThanThePresentOneIsDroppedAndItsBlockDeleted();
@Test void withTheSwitchOffTheResultIsDroppedAndItsBlockDeleted();
@Test void theNewestTwoReadyCachesStay();
@Test void aCacheThatAnOpenCheckNamesStays();                // the third newest, named by a check in state sent
@Test void aRegistryThatRefusesTheDeletionLeavesTheRowAsUndeletable();   // the answer names it; no second try by itself
@Test void aDeletedRepositoryLosesItsCaches();
@Test void withTheModeOffNothingIsAskedAndNoCheckGetsACache();
@Test void aViewerMayReadAndMayNotFillOrDelete();
```

- [ ] **Step 2: Implement.** `CacheCleanUp` runs every 10 minutes: it sets a row to `deleting` under its lock when no open check names it, commits, asks the registry, and writes the end. The registry is never asked under a lock. `CacheWants` reads the present setup, never the preparation of the item: the cache is for the next tickets.
- [ ] **Step 3: Push; CI is green.** Commit `Start cache fills and remove old caches`, with the fragment `internal-library-cache.md` (nothing is visible yet).

### Task 12: The screens

**Files:**
- Modify first: `docs/superpowers/specs/verify-tool-blocks/body.html` (four new states), new pictures beside the old ones
- Create: `spire-ui/src/components/repositories/factory/checks/{CacheBox,FillCommand}.tsx`, `cacheWords.ts`, `libraryCacheApi.ts`, and tests
- Modify: `BuildStep.tsx`, `buildDefaultsApi.ts`, `VerifyResult.tsx`, `spire-ui/docs/WIDGETS.md`; `spire.check-cache.mode` default `on`

- [ ] **Step 1: Pictures first.** The approved mock shows Ready, Filling, Not filled yet, Off (no internet) and Not saved (public). Add to the mock: **Fill failed** (the reason, "try 2 of 3, next at 14:20", Fill again), **Needs a registry**, **No run worker can fill**, and the line **"Not deleted in the registry:"** with the image names. Show the operator, and build only what is accepted.
- [ ] **Step 2: Write the tests:** each state has its own pill and sentence, and an unknown state or reason gets a general sentence, never "Ready"; the switch off shows "Each check downloads every library again."; Delete asks in `ConfirmDialog`; the fill command has its own tool picker with the rules of `toolRules.ts`; "Use the check commands" clears it; a viewer sees no button; the verify step says "Library cache: used, filled from `main`.", "Library cache: not used." or "Library cache: it was gone, so the checks ran without it."; a result with no `cache` field shows no line.
- [ ] **Step 3: Build it** as the pictures. The box reads `libraryCacheKey(repositoryId)` through `useQuery` on open and again after each action. It does not poll and has no push (Decision 9). The words are in `cacheWords.ts` only.
- [ ] **Step 4: Push; CI is green.** Put each state beside its picture, dark and light, 1280 and 520 wide, and show the operator before the merge.
- [ ] **Step 5: Commit** `Show and control the library cache`, with `added-library-cache.md`.

### Task 13: Live proof and docs

**Files:** `docs/factory/LIBRARY-CACHE-ACCEPTANCE.md`, `docs/DECISIONS.md` (ADR-032 and ADR-046 amended), `docs/SECURITY.md`, `docs/UNVERIFIED.md`, `docs/CONTRACT.md`, `docs/DATA-MODEL.md`, `docs/HISTORY.md`, `docs/factory/RUN-TOPOLOGY.md`, `deploy/README.md`, `CLAUDE.md`

- [ ] **Step 1: Prove on Docker and on local kind,** with a stand-in agent and a local registry with a login: a Maven repository and a Yarn repository. The first verify starts a fill; the second check with an unchanged `pom.xml` has no line "Downloaded from" for a library that the cache holds.
- [ ] **Step 2: Prove the own copy.** A check writes a false library into its folder. The next check reads the true bytes.
- [ ] **Step 3: Prove the refusals.** A registry that a stranger can read: "Not saved", and the registry holds no cache. Internet Off: no fill in the queue. A cache deleted by hand in the registry: the check passes without it.
- [ ] **Step 4: Prove the boundary.** Two repositories with the same tools: two cache names, and no request of one check names the other.
- [ ] **Step 5: Look for a login.** `docker inspect`, `kubectl get pod -o yaml`, and a search inside a running step find neither the forge credential nor the registry login. After the fill no Secret, claim or pod of it is left.
- [ ] **Step 6: Stop a worker in a fill.** Nothing is saved, the next worker removes the unit, and the fill is tried again.
- [ ] **Step 7: Write the record and the docs.** `SECURITY.md` says: a cache image stays on a node after its pull, and a pod there that names its digest needs no login; bad code on the target branch can put a bad library into the cache. Say plainly what was not tried: `spired.dev`, arm64, each registry vendor that was not used, a fill next to a drain.
- [ ] **Step 8: Commit** `Prove the library cache`, set `review: requested`, and wait for the review.

### Task 14: A Docker host with no registry

**Files:** `DockerFillUnits` (a kept volume `spire-cache-<repository id>-<key>` with `layer.tar.gz`), `LocalImages` (an archive with one more layer), `CheckImages`, `CacheCleanUp` (a command to the host), `SlotNeeds` (the host of the cache)

- [ ] **Step 1:** Write the tests: the pack writes the layer to the kept volume and uploads nothing; the image is loaded with the cache as its last layer; a second host gets no cache and the page says "needs a registry"; the clean-up removes the volume on its own host only.
- [ ] **Step 2:** Implement, push, read CI, prove on the local stack. Commit `Keep the library cache in the daemon of one Docker host`.

---

## Upgrade and rollback

- **Order:** run workers first, then every orchestrator. Put it in `docs/HISTORY.md` with each pull request that changes a wire record (4, 5).
- **New orchestrator, old run worker:** it gets no fill (`fills_caches` is null). When a partition moves and it gets one, it dead-letters the command (`RunCommandDeserializer`), and the fill ends `fill_silent`. It ignores `cache` on a check, so the check runs without one.
- **Old orchestrator, new run worker:** no fill is sent, no cache is given, a `basis` in a result is ignored.
- **Old orchestrator beside a new one:** stop every old one before the first new one starts. An old one cannot read `RunCacheFilled` (Task 9, step 1 says what it does then).
- **Rollback:** set `SPIRE_CHECK_LIBRARY_CACHE=off` first, wait until no fill is open, then roll back. The tables stay and harm nothing. Cache images stay in the registry: the new version deletes them, an old one does not know them. The answer names them.

## Decisions

The design is silent on these, or cannot work with the code as it is.

| # | Decision | Why | Cost if wrong |
|---|---|---|---|
| 1 | The folders and dependency files are a table in Java (`LibraryCache`), by tool kind, not a field of each block in the catalog | The base sets the folders for all tools, and a JDK alone must cache for `./mvnw` and `./gradlew` | A later move into the catalog; `FORMAT` changes and every cache fills once more |
| 2 | A verify reports the dependencies of its build's **base commit**, not of the present head of the target branch | The prepare step has that commit already; no second fetch with the credential | The cache is one merge behind until the next build starts |
| 3 | A fill starts with an empty cache, never on top of the old one | Else a cache only grows, and a bad library stays for ever | A fill downloads everything each time |
| 4 | A cache is too old after 14 days (`spire.check-cache.max-age`) | Snapshot versions and plugin lists change without a change of a file | More or fewer fills; one setting |
| 5 | One cache serves both processor types. The layer goes into every platform of the image | The worker on Kubernetes does not know the node of a check | On the other processor type some libraries download again |
| 6 | Nobody can stop a running fill. An unwanted one ends in its own time and its result is dropped | A stop needs a stored cancel as `RunCancels`, for a run of the lowest value | A fill that nobody wants holds a slot for the verify time limit at most |
| 7 | With no internet setting the fill is queued, and a Kubernetes worker answers `no_internet` before any object | The orchestrator does not know the arm of a worker, by rule | One slot for a moment; the page still says why |
| 8 | The Image registries **Test** does not say that strangers cannot read | Visibility is per image name, and the test writes another name than a cache | One sentence of the mock is not shown |
| 9 | The cache box has no push. It reads on open and after an action | No feed exists for a repository, and no screen may poll | A person opens the tab again to see that a fill ended |
| 10 | Fills are in the order and the counts, not in the rows of the work item screens | A fill has no work item | A person sees a used slot with no row; the cache box says "Filling" |
| 11 | The orchestrator deletes caches in the registry itself | It already talks to the registry for **Test**, and a delete needs no unit | The orchestrator needs a way to a registry that only the cluster can reach; then rows stay `undeletable` |
| 12 | The image of a check with a cache is saved under the cache's name, with copies of the tool layers | One manifest needs all its layers in one repository | More bytes in a registry that does not share layers between names |
| 13 | A check whose cache image does not come is run once more without the cache | A 2 GiB layer can be slower than the 300 s that a pull may take | The checks before it run twice |
| 14 | The pack writes the layer twice (once for the digest, once for the upload) and uses no disk | A third of the claim would be a copy; an upload with a known digest is the proven path | About twice the pack time |
| 15 | The fill result is stored in the run worker before it is sent | A lost result costs a whole fill | One table and one sweep |
| 16 | Retry waits: 10 minutes, then 1 hour; three tries for one recipe and hash | The design leaves the times open | Changed in one class |
| 17 | `SPIRE_CHECK_LIBRARY_CACHE` stays as a deployment setting after pull request 6 | An operator can turn the cache off for all repositories at once, and a rollback needs it | One more setting to document |
| 18 | A step of a fill always ends with 0, and its exit code is not kept | "All of them run, whatever the exit codes are"; an init container that fails stops its pod | The page cannot say which command failed in a fill |

## Questions for the operator

**Answered on 2027-01-01:** start the trial; question 1: **A**, build it; question 2: **A**, when Task 1 shows that the variable works.

**1. A Docker host with no registry.** The design says that the cache is then in the daemon of that host.
- A: build it (Task 14): a kept volume, its own load path, its own clean-up. About one pull request more.
- B: leave it out. The box says "Select an image registry to keep libraries." The tools still work without a registry.
- **My pick: B.** The path is used by one kind of setup, and every other part works without it. It can follow later.

**2. The Maven wrapper.** `./mvnw` downloads Maven itself into `~/.m2/wrapper`, which is outside the cache.
- A: publish `spire-check-base` again with `MAVEN_USER_HOME`. It needs one publish run by you, and tickets prepared later get new image names.
- B: leave the base. Each check with `./mvnw` downloads Maven (about 9 MB) again.
- **My pick: A,** when Task 1 shows that the variable works.

## Risks that reading could not settle

1. **How Gradle, npm, Yarn and pnpm read a cache from an image layer,** and how much time each saves. Only Maven was measured. Task 1.
2. **What real registries answer a stranger** for a private image. A registry that answers 404 gets no cache (`cache_place_unclear`). GHCR, Docker Hub and Harbor are not measured.
3. **`subPath` mounts and the owner of new folders** on block storage (Longhorn, DOKS). Task 1 tries kind only.
4. **The orchestrator's consumer of `cs.run-verifications` and a type it does not know.** Not traced; Task 9, step 1.
5. **Code that expects a work item for each waiting row** (`FactoryQueueView`, notices, the queue screens). Task 10 must find each place.
6. **The pull time of a large cache layer** from a remote registry. Decision 13 covers the failure, not the lost time.
7. **A cache image on a node** can be used by another pod there without a login. The plan documents it and does not close it.
8. **pnpm with its store and the project on two file systems** copies files and does not link them. The saving can be small.
9. **A repository that turns Yarn's global cache off** keeps its libraries in the work tree, and the cache holds nothing for it.
10. **A full disk during the steps** can leave a cache that is under the limit and not complete. Tools write a file whole or not at all in most cases; that is not proven.

## Spec coverage

| Spec | Task |
|---|---|
| One cache block for each repository, last layer, all checks share it | 2, 3, 7 |
| Filling: clone, commands, pack; no step has the login of another | 4, 5, 6, 9 |
| All commands run whatever the exit codes | 5 |
| Size limit, time limit, a fill over either saves nothing | 3, 5, 9 |
| Command that fills the cache, with its own tools | 10, 11, 12 |
| A fill needs the internet; never wider access than the checks | 5, 6, 11 |
| When it is filled; lowest rank; a build slot; one for each repository; three tries | 8, 10, 11 |
| A check may write; the change ends with the container | 1, 13 |
| Private libraries: the read without a login before each save | 3, 4, 9 |
| Docker without a registry | 14, Question 1 |
| Clean-up; a registry that refuses a deletion | 11, 12 |
| The setup line and the verify line | 12 |
| Which cache a check used is recorded, not bound | 7 |
| "Done when" 3 and 4 | 13 |
