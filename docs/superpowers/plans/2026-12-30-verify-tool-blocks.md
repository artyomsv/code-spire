# Tools for each check: Implementation Plan (parts 1 and 2)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A person picks the tools of each check command, and the app makes, keeps and uses a small image that holds only those tools.

**Architecture:** CI publishes one small base image and one single-layer image for each tool version. The orchestrator turns the picked tools into digests and binds them to the approval. The run worker writes an image manifest that points to the existing layers (no build, no container) and saves it in the selected registry, or loads it into its own Docker daemon. Verify then runs each check in its own image, by digest.

**Tech Stack:** Java 25, Quarkus 3.38.3, Gradle Kotlin DSL, Postgres and Flyway, OCI distribution API over Apache HttpClient 5, docker-java, fabric8, React with React Query, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md`, with the approved pictures and the mock source in `docs/superpowers/specs/verify-tool-blocks/`.

**What this plan leaves out:** part 3 of the spec, the library cache. Task 1 measures whether the cache is worth it, and its numbers decide how it is built. Its plan is written after Task 1. Until then no screen shows the cache box of the mock.

## Global Constraints

- **No build, test or lint runs on this host.** Push, then read `gh pr checks <n>` over REST and `gh run view <id> --log-failed`. Image builds for the live trial are allowed, with at most 4 cores.
- Where a step says "CI is green", the named test must be in the log of that run. Prove each guard once: break the production line on the branch, read that exactly this test fails, and restore the line.
- Live tests run on the local stack and on local kind only, never on `spired.dev`.
- A check never gets a registry login in its environment, files or mounts. A check never falls back to the agent image.
- Checks run by digest, never by a tag. Published blocks are never deleted.
- Registry addresses are HTTPS only and are checked at each connect with `NetworkAddresses`. No address, login or registry answer goes into a log line or an exception.
- There is no environment variable for a registry login. `SPIRE_RUN_REGISTRY_*` stays as it is.
- Tools are hashed into `WorkPreparation.binding()` only when set, and not under a new binding version.
- Blocks write only below `/opt/spire/tools/<tool>/<version>`; library folders are below `/opt/spire/cache`; the user is 1001.
- New reason, exact text: `check_image_unavailable`. It is `UNVERIFIED` and a person may accept it.
- No screen, field or branch for custom images. Nothing after the image is resolved may ask which source it had.
- lucide icons only. No new user-visible use of "Code Spire". No sign of AI authorship in commits. Name issues and pull requests as `owner/repo#N`, with no closing keyword.
- Each task ends in this order: commit, push, read CI, repair.
- The migrations are V221 (Task 5), V222 and V223 (Task 7). For a new one take the next free number: look at `origin/master` before each push, because other work lands daily.
- Each pull request has a changelog fragment and its docs in the same commit as the change.

## Review Focus

1. **A blank command between two others.** `BuildDefaults` drops blank lines. The tools of the dropped line must go with it, or every later check runs with the wrong tools. (Task 7)
2. **A run worker of the old version during an upgrade.** It would ignore the tools and run the check in the agent image. It must never get such a check. (Task 9)
3. **A long copy of layers outlives the registry's token.** The copy asks for a new token once and goes on. (Task 4)
4. **An address typed as `https://registry.example.com/team/`.** The form refuses it in words or stores the clean host; it never makes a false image name. (Task 5)
5. **The worker stops, or the build is stopped, while layers are copied.** The next worker reports the check; nothing says "failed". (Task 9)

## Files

| Place | Responsibility |
|---|---|
| `spire-check-tools/` (new module, no framework) | The catalog file, its reader, and the rules for a list of tools |
| `spire-image-store/` (new module, no framework) | The registry client, image composition, the registry test |
| `deploy/tools/` (new) | Recipes of the base and the blocks |
| `.github/workflows/tools.yml` (new) | Builds, tests, scans, signs and publishes blocks |
| `spire-contract` `work/CheckImage`, `work/ToolBlock`, `image/ImageRegistryConnection`, `image/SealedImageRegistry` | What is bound and what travels |
| `spire-orchestrator` package `imageregistry` | Saved registries, their cipher, the settings API |
| `spire-orchestrator` `factory/CheckTools` | Picked tools: checks at save, options, digests for a preparation |
| `spire-run-worker` `CheckImages` | Makes or finds the image of each check |
| `spire-ui` `components/image-registries/`, `components/repositories/factory/checks/` | The new page and the list of checks |

**Before Task 2:** bring this branch up to `origin/master`.

**Pull requests:** A = Task 2, and Task 3 steps 1 to 4 and 7. After A is merged, a person does Task 3 step 5: the publish. B = Task 3 step 6 (the published digests) and Tasks 4 to 6. C = Tasks 7 to 11. A and B change nothing that an operator can use in a build, so master stays releasable after each one.

---

### Task 1: Trial (thrown away)

**Files:** everything in the scratchpad. Only the record is kept: `docs/superpowers/specs/2026-12-30-verify-tool-blocks-trial.md`.

- [ ] **Step 1: Make the parts by hand.** A Debian slim base, a JDK 21 layer and a Maven 3.9 layer, each a separate image. Write a small node script that reads their manifests and writes a new manifest and config that point to the same layers. No `docker build` for the stacked image.
- [ ] **Step 2: Load and push it.** `docker load` the result, and push the same bytes to a local `registry:2` that kind can reach. Success: `java -version` and `mvn -version` answer as user 1001 on Docker and in a kind pod with `restricted` security.
- [ ] **Step 3: Run a real repository.** `spring-projects/spring-petclinic` at one pinned commit, command `mvn -B test`. Make a cache layer from `/opt/spire/cache/maven` after one run.
- [ ] **Step 4: Measure.** Five runs of each case, median and range: {Docker, kind} × {no cache, cache} × {layers present, layers pulled}. Write down layer sizes, pull time, and the time to make the image.
- [ ] **Step 5: Write the record** with the commit, the commands and the raw times. Remove the containers, images and the kind cluster that this task made; leave the cluster `spire-slice3` alone.
- [ ] **Step 6: Stop and report to the operator.** If stacking does not work on one runtime, everything stops. If the cache saves less than 30% of the check's time on a node that has the layers, only part 3 stops. Go on with Task 2 only after the operator's answer.

### Task 2: The catalog and the rules for a list of tools

**Files:**
- Create: `spire-check-tools/build.gradle.kts`, `spire-check-tools/src/main/java/dev/codespire/checktools/{ToolCatalog,Tool,ToolKind,ToolChoice}.java`, `spire-check-tools/src/main/resources/check-tools.yaml`
- Create: `spire-contract/src/main/java/dev/codespire/contract/work/{ToolBlock,CheckImage}.java`
- Modify: `settings.gradle.kts`, `Dockerfile` (COPY of the module's build file, or `ImageBuildSeesEveryModuleTest` fails), the `testFast` list
- Test: `ToolCatalogTest`, `ToolChoiceTest`, `CheckImageTest`

**Interfaces — Produces:**

```java
// spire-contract
record ToolBlock(String id, String image /* repository@sha256:… */, List<String> path, Map<String,String> environment) {}
record CheckImage(String base /* repository@sha256:…, null = the agent image */, List<ToolBlock> blocks) {
    static final CheckImage AGENT;            // base null, no blocks
    boolean isAgent();
    String key();                             // 64 hex; throws for AGENT
}
// spire-check-tools
enum ToolKind { JDK, MAVEN, GRADLE, KOTLIN, NODE, YARN, PNPM }
record Tool(String id, String label, String group, ToolKind kind, Set<ToolKind> needs, ToolBlock block, String fault) {}
final class ToolCatalog { static ToolCatalog shipped(); String base(); List<Tool> tools(); Optional<Tool> find(String id); }
final class ToolChoice {
    static Optional<String> refusal(ToolCatalog catalog, List<String> ids);   // the reason, or empty when the list is good
    static CheckImage image(ToolCatalog catalog, List<String> ids);           // empty list gives AGENT
}
```

- [ ] **Step 1: Write the tests.**

```java
@Test void theSameToolsGiveTheSameKeyInAnyOrder() {
    assertEquals(ToolChoice.image(catalog, List.of("maven39", "jdk21")).key(), ToolChoice.image(catalog, List.of("jdk21", "maven39")).key());
}
@Test void refusals() {
    assertEquals(Optional.of("tool_unknown:nope"), refusal("nope"));
    assertEquals(Optional.of("tool_kind_twice:JDK"), refusal("jdk21", "jdk25"));
    assertEquals(Optional.of("tool_needs:maven39:JDK"), refusal("maven39"));
    assertEquals(Optional.empty(), refusal("jdk21", "maven39"));
}
@Test void theShippedCatalogHasNoToolYet();                   // and theShippedCatalogHasNoBaseYet: pull request B changes both
@Test void noListOfToolsIsTheAgentImage();                    // image(List.of()) == CheckImage.AGENT
@Test void anotherBaseOrBlockDigestGivesAnotherKey();
```

- [ ] **Step 2: Implement.** `key()` is SHA-256 over `v1`, the base and, for each block in id order, its image, its `PATH` entries in their order, and its environment names and values in name order. Each part has its length in front and each list its count, as `WorkPreparation.binding()` does. The unit tests use a test catalog with `TEST` digests; `check-tools.yaml` ships an empty `tools` list and no base until Task 3 fills it, and `theShippedCatalogHasNoToolYet` and `theShippedCatalogHasNoBaseYet` say so. `fault` is null, or one sentence that the picker shows beside a version with a security fault.
- [ ] **Step 3: Push; CI is green** with the three test classes in the `testFast` log.
- [ ] **Step 4: Commit** `Add the catalog of check tools and its rules`.

### Task 3: Publish the blocks

**Files:**
- Create: `deploy/tools/base/Dockerfile`, `deploy/tools/<tool>/Dockerfile`, `deploy/tools/tools.json` (one row for each version: tool, version, download address, SHA-256 for amd64 and arm64, smoke command, licence), `deploy/tools/check-block.sh`, `deploy/tools/README.md`, `.github/workflows/tools.yml`
- Modify: `spire-check-tools/src/main/resources/check-tools.yaml`, `LICENSING.md`

**Interfaces — Produces:** `ghcr.io/artyomsv/spire-check-base` and `ghcr.io/artyomsv/spire-tool-<tool>:<version>-<build number>`, each amd64 and arm64.

- [ ] **Step 1: Write `check-block.sh <image>`.** It fails when the image has more than one layer, when a path in the layer is outside `/opt/spire/tools/<tool>/<version>`, or when a file is setuid. With `--stacked` it runs the smoke command on base + block as user 1001. Give it a `--self-test` with one bad image for each rule.
- [ ] **Step 2: Write the recipes.** A block is `FROM scratch` with one `COPY` from a stage that downloads and checks the SHA-256. Base: Debian slim, `sh`, `git`, `curl`, `unzip`, CA certificates, user 1001, and `/opt/spire/cache` owned by 1001. The base sets the library folders for all tools, so that `./mvnw` and `./gradlew` use them too: `MAVEN_ARGS=-Dmaven.repo.local=/opt/spire/cache/maven`, `GRADLE_USER_HOME`, `npm_config_cache`, `YARN_GLOBAL_FOLDER`, `npm_config_store_dir`, each below `/opt/spire/cache`.
- [ ] **Step 3: First set.** JDK 17, 21, 25 (Temurin), GraalVM Community 21 as a JDK, Maven 3.9, Gradle 8 and 9, the Kotlin compiler, Node 22 and 24 (npm is inside), Yarn 4, pnpm. Read the newest patch version and its checksum from the vendor's page on the day of the work, never from memory. Read each licence; leave out a tool that forbids redistribution and say so in the README.
- [ ] **Step 4: Write `tools.yml`.** On a pull request that touches `deploy/tools/`: build for amd64, run `check-block.sh` and one stacked smoke test with `./mvnw -version` on JDK only. By hand from master: build both architectures on native runners, scan with the pinned Trivy action, push, sign with cosign as `release.yml` does, and print the digests as a ready `check-tools.yaml`. It refuses a tag that exists.
- [ ] **Step 5: Publish.** This needs the operator: merge pull request A, run `tools.yml` by hand, and make the new packages public on GHCR.
- [ ] **Step 6: Put the printed digests into `check-tools.yaml`**, on the branch of Tasks 7 to 10 and after Task 9. Before that the run worker does not use the images, and a check with tools would run in the agent image. Replace `theShippedCatalogHasNoToolYet` and `theShippedCatalogHasNoBaseYet` with tests that name the published tools and the base.
- [ ] **Step 7: Commit** `Publish tool blocks for checks`, and the changelog fragment `internal-check-tool-blocks.md`.

### Task 4: Compose an image and save it in a registry

**Files:**
- Create: `spire-image-store/build.gradle.kts`, `spire-image-store/src/main/java/dev/codespire/imagestore/{RegistryAddress,RegistryLogin,RegistryClient,BearerTokens,GuardedDns,ImageComposer,ComposedImage,ImageStore,ImageStoreException,ImageStoreFault}.java`
- Modify: `settings.gradle.kts`, `Dockerfile`, the `testFast` list
- Test: `ImageComposerTest`, `RegistryClientTest`, `ImageCopyTest`, `KeptImageTest`, `ImageLoginTest`, `RegistryProbeTest`, `ImageArchiveTest` (stand-in registries), `ImageStoreRegistryIT` (a real `registry:2` through Testcontainers, in the `testServices` tier; declare the Docker lock that `DockerTestsAreSerialisedTest` asks for if it drives the daemon)

**Interfaces:**
- Consumes: `CheckImage` (Task 2); `NetworkAddresses` from `spire-secrets`.
- Produces:

```java
record RegistryAddress(String host, String pathPrefix) { static RegistryAddress of(String host, String pathPrefix); }
record RegistryLogin(RegistryAddress address, String username, String secret) {}       // toString names neither login nor address
record ComposedImage(String key, String digest, byte[] index, List<Platform> platforms) {}
final class ImageStore implements AutoCloseable {
    ComposedImage compose(CheckImage image);                                             // reads base and blocks, anonymous
    String save(ComposedImage image, RegistryLogin login, BooleanSupplier mayContinue);  // gives host/prefix/spire-check@sha256:…
    void writeArchive(ComposedImage image, String os, String arch, OutputStream out);    // for a Docker daemon
    void test(RegistryLogin login);
}
enum ImageStoreFault { UNREACHABLE, REFUSED_LOGIN, REFUSED_WRITE, FORBIDDEN_ADDRESS, BLOCK_MISSING, BLOCK_CHANGED, TIMED_OUT, STOPPED }
```

- [ ] **Step 1: Write the composer tests.**

```java
@Test void theSameToolsGiveTheSameBytes();                 // two composes, equal index bytes and digest
@Test void layersAreTheBaseThenTheBlocksInKeyOrder();
@Test void thePathOfTheBlocksComesBeforeThePathOfTheBase(); // PATH=/opt/spire/tools/…/bin:<base PATH>
@Test void aManifestThatDoesNotMatchItsBoundDigestIsBlockChanged();
@Test void onlyPlatformsThatEveryPartHasAreInTheIndex();
```

- [ ] **Step 2: Implement `ImageComposer`.** Fixed key order, `created` `1970-01-01T00:00:00Z`, user `1001`, working directory `/workspace`, no entrypoint. Keep composed images in memory by key: the inputs are digests, so an entry never goes stale.
- [ ] **Step 3: Write the store tests.**

```java
@Test void anImageThatIsThereIsNotSentAgain();             // HEAD manifests/<digest> 200, then no POST and no PUT
@Test void onlyMissingLayersAreCopied();
@Test void aTokenThatEndsDuringTheCopyIsRenewedOnce();     // 401 on the second blob, new token, success; a second 401 is REFUSED_LOGIN
@Test void theLoginGoesToTheTokenRealmOfItsOwnRegistryOnly();
@Test void aRedirectToPlainHttpOrToAForbiddenAddressIsRefused();
@Test void aStoppedCallerEndsTheCopyBetweenTwoLayers();    // STOPPED, no manifest was written
@Test void noExceptionNamesTheHostTheUserOrTheAnswer();
```

- [ ] **Step 4: Implement `RegistryClient` and `ImageStore`.** Ask for the computed digest, never for a tag, so nobody can put another image in its place. Stream each layer from its source to the upload; write no file. Order: layers, configs, platform manifests, index, then the tag `<first 40 characters of the key>` so that a registry's clean-up keeps it. An upload `Location` on another host gets no login.
- [ ] **Step 5: `test(login)`** writes a tiny layer, config, platform manifest and index into `spire-check` itself, and last a tag in the form of the tags that `save` writes and unique to the test. It reads them back, and deletes them when the registry allows it. It asks for pull and push, as `save` does; only the deletion asks for the right to delete. Rights are given for each repository, so another name could give the opposite answer.
- [ ] **Step 6: `writeArchive`** writes a tar with an OCI layout and a `manifest.json`, tagged `spire-check:<first 40 characters of the key>`, for one platform.
- [ ] **Step 7: Push; CI is green**, `ImageStoreRegistryIT` included. Commit `Make check images from published layers`.

### Task 5: Saved image registries

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V221__image_registry.sql`; package `dev.codespire.orchestrator.imageregistry`: `ImageRegistryRows`, `ImageRegistryCipher`, `ImageRegistries`, `ImageRegistryResource`, `SealedImageRegistries`
- Create: `spire-contract/src/main/java/dev/codespire/contract/image/{ImageRegistryConnection,SealedImageRegistry}.java`
- Test: `ImageRegistryResourceTest`, `ImageRegistryCipherTest`, `SealedImageRegistriesTest`

**Interfaces:**
- Consumes: `ImageStore.test(RegistryLogin)`.
- Produces: `Optional<SealedImageRegistry> SealedImageRegistries.selected(Connection c, String runId)`; `boolean ImageRegistries.hasSelected()`; `SealedImageRegistry.aadForRun(String runId)` = `"run-registry:" + runId`; the API `/api/settings/image-registries` for `spire-admin` only: `GET`, `POST`, `PUT /{id}`, `PUT /{id}/selected`, `DELETE /{id}`, `POST /test`.

- [ ] **Step 1: Migration.** `image_registry(id uuid pk, host text, path_prefix text, username text, secret text, selected boolean, revision bigint, updated_by text, updated_at timestamptz)`, one unique partial index on `selected` where true, unique `(host, path_prefix)`.
- [ ] **Step 2: Write the tests.**

```java
@Test void theSecretIsNeverInAnAnswer();                          // GET after a save has secretSet true and no secret
@Test void aSecretMovedToAnotherRowOrHostDoesNotOpen();
@Test void theFirstRegistryIsSelectedAndOnlyOneCanBe();
@Test void anEditWithoutASecretKeepsItOnlyForTheSameHostPathAndUser();  // else 400 registry_secret_required
@Test void addressesAreCleanedOrRefused();
    // "https://registry.example.com/" -> host registry.example.com; "registry.example.com/team" -> 400 registry_address_has_path
    // "http://registry.example.com" -> 400 registry_not_https; "/Team/" as path -> 400 registry_path_invalid; "" is a legal path
@Test void aStaleRevisionIs409();
@Test void aViewerIs403OnEveryCall();
```

- [ ] **Step 3: Implement**, after the pattern of `BuildStoreResource`, `BuildStoreCipher` and `SealedBuildStores`. The AAD is `image-registry:<id>:secret:` and the length-delimited host, path and user name. `POST /test` answers `{ok, cause}` with the lower-case name of an `ImageStoreFault`.
- [ ] **Step 4: Push; CI is green.** Commit `Store image registry logins`.

### Task 6: The page Image registries

**Files:**
- Create: `spire-ui/src/components/image-registries/{ImageRegistries,RegistryForm}.tsx`, `imageRegistriesApi.ts`, and their tests
- Modify: `spire-ui/src/App.tsx` (rail entry and route `/settings/image-registries`)

**Interfaces — Consumes:** the API of Task 5. Read it through `useQuery` and write through `liveCache.ts`; Edit waits for a read made on this visit.

- [ ] **Step 1: Write the tests:** shows an honest empty state; Test shows the passed sentence; each cause has its own sentence; Edit never shows a saved secret; Delete asks in `ConfirmDialog`; "Save images here" moves the green pill to one row only.
- [ ] **Step 2: Build it** as `verify-tool-blocks/image-registries.png`, with the texts of the mock. The sentence after a passed test says only what the test proves: "Test passed: the app can save and read images here." (The mock also speaks of strangers; that test belongs to part 3.)
- [ ] **Step 3: Push; CI is green.** Put the page beside the picture and show the operator before the merge.
- [ ] **Step 4: Commit** `Add the image registries page`, with `added-image-registries.md`.

### Task 7: Keep the tools in the build setup and bind them

**Files:**
- Create: `V222__check_tools.sql` (`repository_build_defaults.verify_tools jsonb NOT NULL DEFAULT '[]'`), `spire-orchestrator/.../factory/CheckTools.java`
- Create, for `checkImages` of the options: `ToolImages` and `V223__run_worker_tool_images.sql` (a nullable text column on `run_worker`). Modify: `RunWorkerStatus` (`toolImages`), `RunWorkerStatusReporter`, `RunWorkers`, the contract snapshot
- Modify: `BuildDefaults` (`Defaults`, `Input`, `save`, `read`), `RepositoryBuildResource.Options`, `WorkPreparation`, `WorkPreparationSweep:172`, `WorkPreparationResource:155`, `WorkDraftRegistration:96`, `WorkPlanRestart:125`, `WorkPreparationComments:48`
- Test: `BuildDefaultsToolsTest`, `CheckToolsTest`, `WorkPreparationToolsTest`

**Interfaces — Produces:**

```java
// Defaults and Input get: List<List<String>> verifyTools   (one list for each command, same order; null in Input = unknown to the caller)
CheckTools.images(BuildDefaults.Defaults setup) -> List<CheckImage>    // empty when no check has tools
WorkPreparation.withCheckImages(List<CheckImage> images); List<CheckImage> checkImages()
// Options gets: List<ToolOffer> tools  (id, label, group, kind, needs, fault)  and  String checkImages  = READY | REGISTRY_REQUIRED | NO_WORKER
enum ToolImages { LOCAL, REGISTRY_REQUIRED }             // null on the status = a worker of an older version, which cannot do it
```

- [ ] **Step 1: Write the setup tests.**

```java
@Test void aBlankCommandTakesItsToolsWithIt();   // commands ["a"," ","b"], tools [[x],[y],[z]] -> stored ["a","b"], [[x],[z]]
@Test void aListOfAnotherLengthIsRefused();      // verify_tools_mismatch
@Test void aBadChoiceIsRefusedWithItsCheck();    // "verify_tools:2:tool_needs:maven39:JDK"
@Test void aCallerThatSendsNoToolsKeepsThemWhileTheCommandsAreUnchanged(); // changed commands with stored tools: verify_tools_required
@Test void toolsWithoutARegistryAreRefusedWhenAWorkerNeedsOne();   // image_registry_required
@Test void toolsAreSavedWhenNoWorkerIsUp();
```

- [ ] **Step 2: Write the binding tests.**

```java
@Test void aPreparationWithoutToolsHashesAsBefore();        // a constant taken from master before the change
@Test void aPreparationWhereEveryCheckUsesTheAgentImageHashesAsBefore();
@Test void anotherBlockDigestPathOrVariableChangesTheHash();
@Test void movingAToolToAnotherCheckChangesTheHash();
@Test void aListOfImagesOfAnotherLengthThanTheCommandsIsRefused();
@Test void everyWitherKeepsTheImages();                      // withAgentInternet, withToolchain and the copies at :106 and :115
```

- [ ] **Step 3: Implement.** A list with only `CheckImage.AGENT` becomes the empty list. Append the word `tools` and length-delimited parts to `binding()`, last and only when set. `STEPS_BINDING` stays 6. All four places that make a preparation call `CheckTools.images`.
- [ ] **Step 4: Push; CI is green.** Commit `Bind the tools of each check to the approval`.

### Task 8: Pull a private image, on both runtimes

**Files:**
- Modify: `spire-runtime` `VerifyUnitSpec` (`withPull(RegistryCredential)`), `VerifyRun` (`imageUnavailable`), new `spire-runtime/.../LocalImages.java`
- Modify: `spire-runtime-docker` `DockerVerifyUnits`, `DockerRunRuntime`; new `DockerLocalImages`
- Modify: `spire-runtime-k8s` `VerifyUnits`, `VerifyPods`, `VerifyNames`, `VerifySecrets`, `VerifyWait`, `VerifyReport`
- Test: `DockerCheckImageIT`, `VerifyPullSecretTest`, `VerifyUnitsImageTest`, and one case in the kind verify test

**Interfaces — Produces:**

```java
interface LocalImages {                                  // only the Docker arm has one
    Optional<String> find(String key);                   // the image id
    String load(String key, Consumer<OutputStream> archive);
    String os(); String arch();
}
VerifyUnitSpec.pull()                                    // RegistryCredential or null; toString stays masked
VerifyRun.imageUnavailable()                             // false through every existing constructor
```

- [ ] **Step 1: Write the tests.**

```java
@Test void theChecksPodNamesThePullSecretAndNoContainerMountsIt();
@Test void thePreparePodAndTheProxyPodDoNotNameIt();
@Test void thePullSecretGoesWithTheAttempt();            // VerifySecrets.of(run, attempt) has it; removed after a pass, a stop and a failed create
@Test void anImageThatCannotBePulledIsImageUnavailable(); // the second check's too, with the first check's result kept
@Test void aCheckSeesNoLoginInItsEnvironmentFilesOrMounts(); // both runtimes: env, mounts, a search of / for the TEST secret
@Test void theDockerArmPullsWithTheLoginOfThisUnitOnly();
```

- [ ] **Step 2: Implement on Kubernetes.** A Secret of type `kubernetes.io/dockerconfigjson`, named for the attempt, owned by the anchor, made just before the checks pod and deleted with it. The worker's Role already has create and delete on Secrets; it must not grow.
- [ ] **Step 3: Implement on Docker.** `DockerLocalImages` loads the archive and gives back the image id, because a local image has no registry digest. Checks run by that id.
- [ ] **Step 4: Push; CI is green**, the kind job included. Commit `Pull check images with a login of their own`.

### Task 9: Make the images in the run worker

**Files:**
- Create: `spire-run-worker/.../CheckImages.java`
- Modify: `RunCommand.VerifyWork` (`images`, `registry`), `HeldUnitSuccessors.verifyUnit`, `WorkVerifyWorker.verified`, `WorkVerifyStore.claim`, `VerifyOutcomes`, `WorkVerification` (the reason, in both sets), `WorkVerifyDispatcher`. `ToolImages`, its field in the status and its column are there since Task 7
- Test: `CheckImagesTest`, `VerifyOutcomesTest`, `WorkVerifyWorkerTest`, `WorkVerifyDispatcherToolsTest`, the contract snapshot

**Interfaces — Produces:**

```java
record CheckImages.Resolved(List<String> images, RegistryCredential pull) {}   // one image for each check
CheckImages.Resolved resolve(RunCommand.VerifyWork command, String agentImage, BooleanSupplier mayContinue)
```

- [ ] **Step 1: Write the tests.**

```java
@Test void aCheckWithoutToolsUsesTheAgentImage();
@Test void twoChecksWithTheSameToolsMakeOneImage();
@Test void withARegistryTheImageIsSavedThereOnBothRuntimes();
@Test void withoutARegistryDockerLoadsItAndKubernetesIsUnavailable();
@Test void anImageThatCannotBeMadeIsNeverTheAgentImage();   // UNVERIFIED, check_image_unavailable, no container was made
@Test void theTimeToMakeTheImageIsTakenFromTheTimeLimit();  // nothing left: timed_out
@Test void aStoppingWorkerLeavesTheCheckToTheNextOne();     // WorkerStopped, no result was stored
@Test void theStoredCommandHasNoRegistry();
@Test void anOldWorkerNeverGetsACheckWithTools();           // answered check_image_unavailable by the orchestrator, nothing sent
@Test void anOldWorkerStillGetsAPlainCheck();
@Test void aPersonMayAcceptAnImageThatIsUnavailable();
```

- [ ] **Step 2: Implement.** Resolve after `mayGoOn` and before `verifyHeld`, inside `WorkerStopped.after`. `VerifyOutcomes` names `check_image_unavailable` after a failed check and before `verify_could_not_run`. Register the registry secret in `LiveSecrets` before use. Keep Apache HttpClient at INFO or above in the run worker too, whatever level the settings have: the same startup step as `HttpClientLogFloor` of the orchestrator, with the tests of `RegistryTransportLogTest` (levels of `org.apache.hc` only, given by a test resource and not by the profile, or they stay low for the other tests). `SecretLogFilter` alone is not enough, because it does not know a token that a registry gives or a signed link. New wire components go through withers that name every component once; null decodes as "no tools".
- [ ] **Step 3: The orchestrator seals the selected registry into the command in `claim`,** with `aadForRun(runId)`. The target worker's `toolImages` decides whether a check with tools may go.
- [ ] **Step 4: Push; CI is green.** Commit `Run each check in an image with its own tools`.

### Task 10: The screens

**Files:**
- Create: `spire-ui/src/components/repositories/factory/checks/{CheckList,CheckRow,ToolPicker}.tsx`, `toolRules.ts`, `ToolChips.tsx`, and tests
- Modify: `BuildStep.tsx:54,94,133,183`, `buildDefaultsApi.ts`, `workPreparationApi.ts`, `DecisionTexts.tsx:33`, `VerifyResult.tsx`, `StepEvidence.tsx`, `workReasons.ts`, `spire-ui/docs/WIDGETS.md`

- [ ] **Step 1: Write the tests:** a move takes the tools with the command; a second JDK is disabled and its title names the first; "Yarn 4 needs Node. Add Node to this check." shows and Save is off; an empty command turns Save off; an old setup without tools shows "none: runs in the agent image, as today" and saves unchanged; `REGISTRY_REQUIRED` with no registry shows a link to Image registries; `NO_WORKER` shows a warning and saves; the plan decision and the verify step name the tools beside each command; Accept unverified is offered for `check_image_unavailable`.
- [ ] **Step 2: Build it** as `pick-tools.png`, `approve-the-plan.png`, `verify-passed.png`, `verify-failed.png` and `verify-no-image.png`, without the cache box and the cache line. The verify step reads the tools from the item's bound preparation, never from the present setup. Take out what is not true any more: the sentence "No check uses these images yet." in `image-registries/ImageRegistries.tsx`, its test, and its line in `docs/UNVERIFIED.md`. When `changelog.d/added-image-registries.md` is not released yet, take the same words out of it too.
- [ ] **Step 3: Push; CI is green.** Put each screen beside its picture, dark and light, 1280 and 520 wide, and show the operator before the merge.
- [ ] **Step 4: Commit** `Pick tools for each check`.

### Task 11: Live proof and docs

**Files:** `docs/factory/CHECK-TOOLS-ACCEPTANCE.md`, `docs/DECISIONS.md` (ADR-032 and ADR-046 amended), `docs/SECURITY.md`, `docs/UNVERIFIED.md`, `docs/CONTRACT.md`, `docs/HISTORY.md` (upgrade: run worker before orchestrator; no rollback of a ticket prepared with tools), `deploy/README.md`, `CLAUDE.md`, `changelog.d/added-check-tools.md`

- [ ] **Step 1: Prove on Docker and on local kind**, with a stand-in agent: a Maven repository on JDK 21 and a Yarn repository on Node 22. Each passes once and fails once for the right reason.
- [ ] **Step 2: Prove the reuse.** A second repository with the same tools: the worker's requests to the registry have no upload.
- [ ] **Step 3: Prove the refusals.** Registry off: the item shows `check_image_unavailable`, and no check container was made. Retry build works when the registry is back.
- [ ] **Step 4: Look for a login.** `docker inspect`, `kubectl get pod -o yaml`, and a search inside a running check find none. After the check no pull Secret is left.
- [ ] **Step 5: Write the record and the docs.** Say plainly what was not tried: `spired.dev`, arm64 checks, each registry vendor that was not used.
- [ ] **Step 6: Commit** `Prove tools for each check`, set `review: requested`, and wait for the review.

---

## Spec coverage

| Spec | Task |
|---|---|
| Tools for each command, picker, refusals in words | 2, 7, 10 |
| Published blocks, base, catalog, licences, scan, signature | 2, 3 |
| Image named by a hash, made without a build, Docker and Kubernetes, two workers at once | 2, 4, 8, 9 |
| `check_image_unavailable`, no fallback, inside the time limit | 9 |
| Registry card and logins, address guard, pull Secret for one pod | 4, 5, 6, 8 |
| Binding of digests, `PATH` and environment; old hashes unchanged | 7 |
| Tools beside each command in the decision and in verify | 10 |
| Room for custom images | 2 and 9: after `resolve` there are only image names and one login |
| Library cache: fill, trigger, clean-up, privacy test, setup line | its own plan, after Task 1 |
| "Done when" 1, 2 and 5 | 8, 11 |
| "Done when" 3 and 4 (the cache) | its own plan |
