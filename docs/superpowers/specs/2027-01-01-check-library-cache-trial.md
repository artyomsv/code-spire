# Trial: one library cache for checks of different tools

Task 1 of the library cache (`docs/superpowers/plans/2027-01-01-check-library-cache.md`). The code of the trial is thrown
away. It follows the first trial (`2026-12-30-verify-tool-blocks-trial.md`), which measured Maven only.
All numbers are measured on one Windows PC with Docker Desktop (Docker 29.8.0, overlay2 store) and a local kind cluster
(kind 0.33.0, node `v1.37.0`), on 2027-01-01. All containers of the trial shared 4 processor cores.

## Answer

- **The plan works.** One disk, filled by checks of two different images, became one layer. Maven, Gradle, npm, Yarn and
  pnpm all read it, and a check can write beside it and over it. Steps 1, 2, 3 and 5 passed, so the plan does not stop.
- **Only Gradle saves more than 30%** of its check's time (45.7%). **Maven is near the line: 26.7%.** npm, Yarn and pnpm
  are clearly below it.
- `MAVEN_USER_HOME` works: the wrapper's own Maven is in the cache and is used again with the network closed.

## For the operator

Time of the whole check command on a node that has the layers: median of 5 runs, seconds.

| Tool | Project | Without | With | Saved | Downloads without | Downloads with | Advice |
|---|---|---|---|---|---|---|---|
| Gradle, `./gradlew` | spring-petclinic | 177.0 | 96.0 | **45.7%** (81.0 s) | 938 files, 378 MB | 0 | **Keep** |
| Maven, `./mvnw` | spring-petclinic | 69.9 | 51.2 | **26.7%** (18.7 s) | 1012 files, 241 MB | 0 | **Keep**, although it is below 30% here |
| Yarn 4 | synckit | 59.6 | 48.8 | **18.1%** (10.8 s) | 1192 packages, 111 MB | 0 | Drop |
| npm | css-loader | 72.8 | 63.8 | **12.4%** (9.0 s) | 1458 files, 58 MB | 0 libraries, 1 MB of other requests | Drop |
| npm, second project | NestJS starter | 19.0 | 20.5 | **-8.2%** (1.6 s slower) | 340 files, 63 MB | 0 libraries, 0.4 MB of other requests | Drop |
| pnpm 12 | react-hook-form | 32.1 | 28.4 | **11.4%** (3.7 s) | 672 packages, 101 MB | 0 libraries, 0.7 MB of other requests | Drop |

By the rule of the plan, `maven`, `maven-wrapper`, `npm`, `yarn` and `pnpm` get no folder. The advice differs for Maven only:

- The first trial measured 29.5% to 36.7% for `mvn` on the same project, so Maven is on both sides of the line.
- A JDK image has the Maven and the Gradle folder together, and the code for one serves the other.
- Against it: the Maven layer is 186 MB. At 100 Mbit/s a node that does not have it needs about 15 s for it (computed, not
  measured), and the check saves 18.7 s. So on such a node almost nothing is saved.

The Node tools spend their time on unpacking and on the tests, and a cache does not change that. This PC has a fast line:
pnpm got 101 MB within an install of 7.6 s. On a slow line every tool saves more. That was not measured.

## What was used

The published images of `check-tools.yaml` of that day: the base, `jdk17`, `jdk21`, `node24`, `yarn4`, `pnpm12`. No tool image was made.
A script put their layers and the cache layer together with no build, in 230 to 570 ms. The prepare container was
`spire-publisher:0.9.4`. The local `registry:3` had a login with `TEST` values. Each pod ran under `restricted` pod
security as user 1001.

| Project | Commit | Image | Command | Why this one |
|---|---|---|---|---|
| `spring-projects/spring-petclinic` | `3be767b4d6ebde5e331302c546d31a3e6884737c` | `jdk21` | `./mvnw -B test` | The project and commit of the first trial, with a real wrapper (Maven 3.10.2) |
| the same | the same | `jdk17` | `./gradlew --console=plain test` | It has a Gradle wrapper too (9.9.3), so both tools run the same tests. Its build asks for Java 17 |
| `webpack-contrib/css-loader` | `be04ec290ee57bafbc75f5936c1f6a2532681b49` | `node24` | `npm ci && npm test` | A large lock file (770 KB) |
| `nestjs/typescript-starter` | `3096ee7ccefed9afab2835f903ea9ad0956d62c5` | `node24` | `npm ci && npm run build && npm test` | Almost no tests, so the install is most of the time |
| `un-ts/synckit` | `af48169c44b7c3dc7c1ca9f1d28f3d2d45f7403a` | `node24`, `yarn4` | `yarn install --immutable && yarn build && yarn test --testPathIgnorePatterns fixtures.spec` | Yarn 4.19 with its default global cache. The left-out test starts `bun`, which no tool has |
| `react-hook-form/react-hook-form` | `6be0d9ee80b6590991327acd4d01e430486d4390` | `node24`, `pnpm12` | `pnpm install --frozen-lockfile && pnpm test` | It pins no pnpm version, and its tests need no browser |

## The steps

**1. The shared disk on kind: passed.** One claim, mounted twice with `subPath`. The publisher container made both folders. The
`jdk21` check ran the Maven tests. The `node24` check then saw the Maven libraries, a note and `target/classes`, ran
`npm ci`, and wrote to the same note. Everything belonged to 1001.

**2. The shared disk on Docker: passed, with one condition.** An empty volume takes its owner from the image that mounts it first.

| First container that mounts the volume | Owner of `/opt/spire/cache` | Owner of `/workspace` |
|---|---|---|
| A check image | 1001 | **root**, the check cannot write |
| The publisher image | **root**, it cannot write | 1001 |
| Publisher with the work tree only, then a check with both | 1001 | 1001 |

So the prepare container must mount the work tree, and a check must be the first to mount the cache. A later check repaired
the owner of a volume that was still empty.

**3. Pack and use: passed.** The shared disk (283 MB) was packed in 11.6 and 17.0 s and uploaded in 5.2 and 7.5 s. Both packs
gave the same bytes. The Maven check (84 tests, 4 skipped) and the npm check passed from the stacked images with no library
download, and could make a new folder in the cache.

**5. The own copy: passed.** Check 1 wrote a false file over `spring-core-7.1.0.jar`
(`f4781a7e...aa778a` became `67c67852...d9dbb5`). Check 2 read `f4781a7e...aa778a`, as a new pod and as the next container
of the same pod.

**6. Bad content.** What GNU tar does, with the options of the plan:

| In the folder | GNU tar | A pack of plain files and folders only |
|---|---|---|
| Link to `/etc/passwd` | Keeps the link. With `--dereference` it packs **the content of `/etc/passwd`** | Left out |
| Named pipe | Packs it | Left out |
| Setuid and setgid file | Packs it **with both bits** | Packed, the bits are gone when the modes are fixed |
| Folder with setgid | Keeps the bit | Kept the bit, with `--mode=u=rwX,go=rX`. Java must write a fixed mode |
| Second name of one file (hard link) | Packs a link entry | Packed as a file |
| File that 1001 cannot read (mode 000) | Ends with code 2 | Left out |
| Socket | Leaves it out with a warning | Left out |
| Device | Could not be made without rights | - |

**7. Size.** 2048 files of 1 MiB that do not get smaller, so the layer is 2.15 GB.

| Step | Time |
|---|---|
| Pack, 2 times | 125 and 159 s |
| Upload to the registry on the same PC, 2 times | 35 and 27 s |
| The kubelet's pull, 3 times | 94, 73 and **207** s |

Each pull ended inside the 300 s of `SPIRE_RUN_K8S_UNIT_START_TIMEOUT`, but one used two thirds of it, with a registry on the same PC. At
100 Mbit/s the transfer alone is about 172 s more (computed). `gzip -1` in place of `gzip -6` took 90 s in place of 102 s.

**7b. Docker with no registry: passed.** The cache layer was kept on a volume. A container with the daemon's socket sent the base, the JDK and
that layer to the daemon as one archive, with no file between. The daemon had the base and the JDK already.

| Cache layer | Hash twice | Whole load, 3 times |
|---|---|---|
| Maven, 186 MB | 3.7 to 4.7 s | 35.1, 32.4, 36.9 s |
| 2.15 GB | 33 to 35 s | 226, 240, 196 s |

One Maven check ran from the loaded image with the network taken away: 84 tests, 4 skipped, code 0, 47 s. The tool layers came from the
local registry here; only the cache layer was in no registry for the load.

## Each tool

| | Maven | Gradle | npm (css-loader) | Yarn | pnpm |
|---|---|---|---|---|---|
| Reads the layer, writes beside and over it | yes | yes | yes | yes | yes |
| Files, MB unpacked | 3797, 219 | 4984, 516 | 3510, 74 | 1193, 379 | 16264, 377 |
| Layer, MB | 186 | 347 | 45 | 101 | 96 |
| Pack, upload, seconds (one time) | 12.2, 7.5 | 23.7, 8.8 | 2.4, 1.2 | 18.6, 1.8 | 16.1, 2.1 |
| Left out | `_remote.repositories` (661). No `*.lastUpdated` was there | `*.lock`, `gc.properties`, `daemon`, `.tmp` | `_logs` | nothing | `projects` |
| Works without them | yes | yes | yes | nothing to leave out | yes |
| Network closed, the same command | passes | passes | `npm ci` passes, 2 tests fail | passes | passes, with the two variables below |
| Network closed, offline mode | passes (`-o`) | passes (`--offline`) | as above (`--offline`) | Yarn has no such option here; passes | passes (`--offline`) |

"Writes over it" was proven with Maven's file in step 5, and it is the same layer and owner for each tool. Writing beside it was tried with
Maven and npm.

- **npm:** the 2 tests of css-loader read a picture from the internet. They fail with and without a cache when the network is
  closed. The NestJS project passed whole with the network closed. With a full cache npm still asks for its own newest version and for
  security advice.
- **`MAVEN_USER_HOME`:** with `/opt/spire/cache/maven-wrapper` the wrapper put its Maven there (11 MB). With the network closed
  `./mvnw -v` then worked in 0.7 s. Without the variable it failed: "Failed to fetch ... apache-maven-3.10.2-bin.zip".
- **Gradle:** the file `gradle-9.9.3-bin.zip.lck` stays in the layer, because its name does not end in `.lock`. It does no harm.
- **pnpm needs more than its store.** pnpm 12 keeps 108 MB about the packages in `~/.cache/pnpm`. With the store alone and the
  network closed the install had not ended after 8 minutes, and it was stopped. With
  `pnpm_config_cache_dir=/opt/spire/cache/pnpm-cache` it passed. All pnpm numbers above are with that variable and with `PNPM_HOME`.
- **pnpm makes links by itself.** Its store has a link to the project folder. A repository that pins another pnpm version gets more of
  them. The cache worked with all links left out.
- **Yarn with `enableGlobalCache: false`** still fills the global folder (364 MB) and reads it with the network closed. Risk 9 of the plan
  is wrong here.
- **A command that fails can still fill the cache.** The first Yarn fill ended with code 1, because of `bun`, and its cache was complete.

### A fault in the published tools, without any cache

A repository that pins pnpm 11 (`"packageManager": "pnpm@11.23.0"`, as `reduxjs/redux` at
`96510da0fd16671815fa1d8d2890192fe224acd2` does) cannot be checked with `pnpm12` today. pnpm downloads the pinned version, and it stops with
`libatomic.so.1: cannot open shared object file`. The base does not have this library. With `libatomic1` of Debian put beside
it by hand, the install and the 119 tests passed. A pin to 12.30.1 works. The pinned version goes to `~/.local/share/pnpm`; with
`PNPM_HOME=/opt/spire/cache/pnpm-home` it is in the cache.

## Times

kind, layers on the node, a new pod and a fresh copy of the project for each run. The clock runs around the command only. One
warm-up run for each case was dropped, then five runs, with and without the cache in turn. Nothing else of the trial ran beside
a timed series. Median (range), seconds.

| Tool | Cache | Command | Install part | Received, MB |
|---|---|---|---|---|
| Maven | no | 69.9 (69.5-97.3) | - | 241.1 |
| Maven | yes | 51.2 (50.6-53.1) | - | 0.0 |
| Gradle | no | 177.0 (168.5-184.3) | - | 377.6 |
| Gradle | yes | 96.0 (91.4-99.8) | - | 0.0 |
| npm, css-loader | no | 72.8 (69.2-75.9) | 36.2 (34.9-38.3) | 58.3 |
| npm, css-loader | yes | 63.8 (58.8-68.7) | 26.8 (24.3-30.0) | 1.0 |
| npm, NestJS | no | 19.0 (18.4-21.7) | 13.8 (13.2-16.2) | 63.2 |
| npm, NestJS | yes | 20.5 (18.0-20.6) | 12.8 (11.4-14.1) | 0.4 |
| Yarn | no | 59.6 (57.7-66.3) | 33.3 (29.3-36.2) | 110.7 |
| Yarn | yes | 48.8 (46.5-79.6) | 21.4 (20.3-31.1) | 0.0 |
| pnpm | no | 32.1 (31.7-37.8) | 7.6 (6.5-8.8) | 100.6 |
| pnpm | yes | 28.4 (27.3-32.0) | 2.0 (1.8-3.1) | 0.7 |

### Raw command times, seconds, runs 1 to 5

| Tool, cache | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| Maven, no | 71.842 | 69.545 | 97.320 | 69.929 | 69.884 |
| Maven, yes | 51.926 | 53.055 | 51.061 | 51.237 | 50.575 |
| Gradle, no | 168.514 | 171.941 | 184.285 | 176.987 | 178.944 |
| Gradle, yes | 98.435 | 91.418 | 96.018 | 99.833 | 95.095 |
| npm css-loader, no | 72.132 | 75.915 | 69.239 | 72.834 | 73.121 |
| npm css-loader, yes | 59.771 | 63.986 | 58.824 | 63.788 | 68.722 |
| npm NestJS, no | 19.841 | 18.990 | 21.708 | 18.701 | 18.419 |
| npm NestJS, yes | 20.602 | 20.548 | 20.624 | 18.120 | 17.997 |
| Yarn, no | 57.675 | 66.329 | 59.575 | 62.048 | 58.783 |
| Yarn, yes | 46.487 | 48.093 | 48.772 | 50.748 | 79.633 (one test failed) |
| pnpm, no | 31.669 | 37.828 | 31.818 | 36.711 | 32.098 |
| pnpm, yes | 28.447 | 27.250 | 32.044 | 28.134 | 30.376 |

Every run ended with code 0 and the same test result, except one:

- **Yarn with the cache, run 5, failed one test**, "a call that times out at the spin bound aborts the worker". It is a test of a time limit, and
  this run was much slower than the others (its install took 31 s, not 21 s). It is counted. Without it the median of four runs is 48.4 s.
- Maven without the cache, run 3, was slow (97.3 s). The cause is not known.

No runs were added to any series.

## What must change in the plan

1. **Folders (Task 2).** Gradle stays. Maven is for the operator to decide. npm, Yarn and pnpm are out by the rule.
2. **The pack leaves out what is not a plain file or folder, and goes on (Task 3).** It must not refuse the whole fill, because pnpm
   makes a link in each store. The same goes for a file that it cannot read. It writes a fixed mode, also for folders.
3. **On Docker the prepare container must not mount the cache volume (Task 5).** Else the folder belongs to root. On Kubernetes it makes both folders.
4. **`MAVEN_USER_HOME` goes into the base (Task 2, step 3),** if Maven stays.
5. **Put `libatomic1` into the base in the same publish.** This repairs `pnpm12` for repositories that pin pnpm 11, with or without a cache.
6. **The limit of 2 GiB is too near the time limits.** Decision 14 writes the layer twice. At this size that is about 4 to 5 minutes, and the upload comes after it. A pull took
   up to 207 s of 300 s from a registry on the same PC. A limit of 1 GiB would fit better: the largest real cache here was 0.5 GB.
   Decision 13 (one more run without the cache) is needed in any case.
7. **If pnpm comes back later,** it needs `pnpm_config_cache_dir` and `PNPM_HOME`, and leaves out `projects`.
8. **Risk 9 (Yarn's global cache off) did not happen.** See above.

## Not tried

arm64; a real remote registry; a slow line; a node that pulls a real cache layer, by time; block storage with another owner of new folders (kind gives
a folder that everybody can write to, so the group of the pod was not tested); Node 22, GraalVM, Kotlin, Gradle 8; `mvn` and `gradle` from a block
in this trial; more than one node; the product's own code, because none exists yet; Docker's containerd image store.
