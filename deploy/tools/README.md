# Check tool images

A person picks the tools of each check command. The application then makes the image for that command from the images in
this folder: the **base**, and one **block** for each picked tool. It copies the layers and runs no build
(`docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md`). All of them are
published since 2027-01-01, and `check-tools.yaml` names them by digest. Each of the 12 tools ran in a check of the application
on that day, on amd64 (`docs/factory/CHECK-TOOLS-ACCEPTANCE.md`).

| Image | Tag | Content |
|---|---|---|
| `ghcr.io/artyomsv/spire-check-base` | `<version>-<build>` | Debian slim with git, curl, unzip, CA certificates and `libatomic1`, user 1001, and the library folders |
| `ghcr.io/artyomsv/spire-tool-<tool>` | `<version>-<build>` | One layer with one tool version, below `/opt/spire/tools/<tool>/<version>` |

Each is for amd64 and arm64. `<build>` is the field `build` in `tools.json`. There is no `latest`.

## The files

| File | What it is |
|---|---|
| `tools.json` | The one list of tools. The recipes, the workflow and the printed `check-tools.yaml` all read it |
| `base/Dockerfile` | The base |
| `archive/Dockerfile` | The recipe for a tool that is only an archive to unpack |
| `yarn/`, `pnpm/` | The same recipe with the files that the vendor's archive does not hold |
| `check-block.sh` | The rules for a layer, with a self-test, and the run of a tool on the base |
| `layer-headers.mjs` | The one form that the headers of a layer may have, which is the form that BuildKit writes. `check-block.sh` runs it first |
| `tools.sh` | Build, check, publish. The workflow calls it |
| `wrapper-test/` | A project with a generated Maven wrapper. It proves that `./mvnw` needs only a JDK block |

Try one tool on your own machine. It needs Docker, jq, Node and GNU tar (Git Bash is enough on Windows), and it pushes nothing:

```bash
bash deploy/tools/tools.sh make maven39
bash deploy/tools/check-block.sh --self-test
```

The images it makes are named `spire-tools-test-<id>:local`.

### When a layer is refused with `form`

GNU tar lists the layer for `check-block.sh`, and the application's runtime reads it with Go. The two do not read every tar
file in the same way, so `layer-headers.mjs` names what a header may be and refuses the rest. All images of this folder pass.
If a later BuildKit writes something else, find out first how both readers understand it. Then allow that one form, with the
reason beside it. Never skip the check.

## A row of tools.json

`id`, `name`, `label`, `group`, `kind`, `needs`, `path`, `environment` and `fault` go into `check-tools.yaml` with the same values
(`spire-check-tools`, `ToolCatalog`). The others are for the build:

| Field | Meaning |
|---|---|
| `id` | Lower-case letters, digits and single hyphens, once in the file. `base` and `all` have a meaning in `tools.sh` and are refused |
| `name` | The short name that every screen shows: the tool and its version line, as `JDK 21` or `Maven 3.9`. An id is never removed and means one line, so the name must stay true after a rebuild: no full version in it. Letters, digits, dots, hyphens and single spaces, at most 24, and another one for each tool |
| `label` | The full version, which the title of the choice shows |
| `tool`, `version` | The folder of the block, and the name and tag of its image. A tag cannot hold `+`, so JDK `21.0.13.1+2` is `21.0.13.1_2`, as in the vendor's file name |
| `build` | Raise it to publish the same version again, for example after a change of the recipe |
| `recipe` | The folder with the Dockerfile |
| `amd64`, `arm64` | The address and the SHA-256 of the vendor's file. A tool with one file for both has it twice |
| `checksumFrom` | Where the vendor publishes the checksum |
| `smoke` | A command that runs the tool and proves its version |
| `licence`, `licenceFiles`, `source` | The licence, its files inside the block (each must be a file with content, not a link), and where the source code is |

`needs` is what the vendor says: Maven, Gradle and the Kotlin compiler run on Java, and Yarn runs on Node
(`engines` in its package). pnpm 12 is a native program that "does not require Node.js after it is installed"
(<https://pnpm.io/installation>), so it needs nothing. A repository that runs Node scripts picks a Node block too.

A repository can pin another pnpm (`packageManager` in its `package.json`), and pnpm then downloads that one. pnpm 11 needs the
library `libatomic.so.1`. So the base has `libatomic1` from build 2 on, and the `smoke` command of the base fails without it.

## The tools

Read from the vendors on 2026-12-31. Every licence here allows redistribution, so **no tool was left out**.

| id | Version | Licence |
|---|---|---|
| `jdk17`, `jdk21`, `jdk25` | Eclipse Temurin 17.0.21.1+2, 21.0.13.1+2, 25.0.5.1+2 | GPL-2.0 with the Classpath Exception |
| `graalvm21` | GraalVM Community 21.0.2, used as a JDK | GPL-2.0 with the Classpath Exception |
| `maven39` | Apache Maven 3.9.16 | Apache-2.0 |
| `gradle8`, `gradle9` | Gradle 8.14.9, 9.9.4 | Apache-2.0 |
| `kotlin25` | Kotlin compiler 2.5.0 | Apache-2.0 |
| `node22`, `node24` | Node 22.24.0, 24.24.0, with npm | MIT |
| `yarn4` | Yarn 4.19.0 | BSD-2-Clause |
| `pnpm12` | pnpm 12.31.0 | MIT |

`graalvm21` has a `fault`: GraalVM published no Community build of Java 21 after 21.0.2 of January 2024. `node22` and `node24` have one
too, for the npm inside them (the scan of 2027-01-01). Look for a newer Node before you publish them again.

### Checksums

The build downloads the file and stops when its SHA-256 differs. Most vendors publish that SHA-256 (`checksumFrom`).
Two do not:

- **Maven** publishes a SHA-512. The file was downloaded from Maven Central, where old versions stay, and its SHA-512 was
  compared with the one on `downloads.apache.org`. Then the SHA-256 was calculated.
- **Yarn** is a package of the npm registry, which publishes a SHA-512 (`dist.integrity`). The file was downloaded, compared
  with it, and then the SHA-256 was calculated.

```bash
curl -fsSLO https://registry.npmjs.org/@yarnpkg/cli-dist/-/cli-dist-4.19.0.tgz
openssl dgst -sha512 -binary cli-dist-4.19.0.tgz | base64 -w0    # compare with dist.integrity, after "sha512-"
sha256sum cli-dist-4.19.0.tgz
```

For pnpm the SHA-256 is the `digest` that GitHub shows for the file of the release.

## The library folders

Each tool keeps its downloads below `/opt/spire/cache`, which belongs to user 1001. The base sets this, and not a block, so
that a repository's own `./mvnw` and `./gradlew` do the same. Measured on 2026-12-31:

| Variable | Read by |
|---|---|
| `MAVEN_ARGS` | Maven 3.9.0 and later only |
| `MAVEN_OPTS` | Every Maven: a wrapper with 3.6.3, 3.8.9 and 3.9.16 used the folder with it. With `MAVEN_ARGS` alone, 3.6.3 and 3.8.9 wrote to `~/.m2` |
| `GRADLE_USER_HOME` | Gradle and its wrapper |
| `npm_config_cache` | npm |
| `YARN_GLOBAL_FOLDER` | Yarn 2 and later |
| `npm_config_store_dir` | pnpm 10 and older. npm prints one warning about it: `Unknown env config "store-dir"` |
| `pnpm_config_store_dir` | pnpm 11 and later, which ignore the one above |

Both Maven variables are set. `MAVEN_OPTS` alone is lost when a check command sets its own, such as
`MAVEN_OPTS=-Xmx2g ./mvnw test`, and `MAVEN_ARGS` still works then on 3.9. A `-Dmaven.repo.local` in the command wins over
both. One in `.mvn/maven.config` does not win over `MAVEN_ARGS`.

A Maven wrapper keeps the Maven that it downloads in `~/.m2/wrapper`, which is not below the library folder.

## Add or change a version

1. Read the version, the address and the checksum on the vendor's page. Never write them from memory.
2. Read the licence. A tool that forbids redistribution does not go in: name it in this file instead.
3. Change the row, or add one. A new patch of the same line keeps its `id`, so a stored setup gets it for its next ticket.
   Never remove an `id`: a stored setup can name it.
4. For Yarn and pnpm, copy the licence files of that version into their folder.
5. Run `tools.sh make <id>`, and open a pull request. The workflow `tools` builds every image for amd64.

**A security fault.** The scan of a publish only reports (GitHub, Security, Code scanning, category `trivy-tool-<id>`). When
a fixed version exists, change the row. When there is none, write one sentence into `fault`: the picker shows it beside the
version. Then copy that `fault` into `check-tools.yaml`; the image does not change, so nothing is published.

**A fresh base.** The base takes Debian's fixes when it is built. To take newer ones, raise its `build` and publish `base`.
A new base changes nothing until the printed catalog is in a release. Then each new preparation of a ticket takes it.
A ticket that is already prepared keeps the base that it has, also for Retry build, for a fix and after **Re-admit under current policy**, which
keeps the preparation. These make a new preparation, where the page offers them:

- **Prepare again from the ticket**, before the first build;
- **Keep the plan, build it again** and **Write a new plan from the ticket**, in the dialog of **Recheck and resume**;
- **Re-admit under current policy** with **Regenerate specification and plan**. Without that choice it does so only when the plan does not fit the limits any more.

## Publish

1. Merge to `master`.
2. Actions → **tools** → Run workflow on `master`. `all` was for the first time (2027-01-01) and is refused now. Write only the ids that changed, for
   example `base jdk21`. The run stops before any build when one of their tags exists, or when a tool that you did not name
   is not published.
3. Check that each new package is public: GitHub → Packages → the package → Package settings.
4. Put the printed `check-tools.yaml` (job summary, or the artifact) into `spire-check-tools/src/main/resources/`.

Never delete a published image: an approved ticket names its digest.

**What protects a tag.** `tools.sh` looks at the tag directly before each write, the second and third try included, and writes
only when the tag is free. A tag that holds a single image, which somebody pushed by hand, is not free. Then it reads the tag back once, compares both digests, and signs the index that it compared.
One gap is left: somebody with write access can write the same tag in the moment between the look and the write, and ours then
replaces it. GitHub's documentation of the registry names no tag that cannot be replaced, and `docker buildx imagetools` has
no option for a write that fails when the tag exists (read on 2026-12-31). The workflow runs one publish at a time, so only
another writer can cause this. The catalog names digests, so an approved ticket is not affected.

**What a tool is tested on.** Each run tests a tool on a base that it builds at that moment. When you publish only `jdk21`,
that base can hold newer Debian packages than the published base that the catalog names. To test on what you publish, raise
the `build` of the base and publish `base jdk21` together.

**When a publish stops half way.** Open that run and choose **Re-run failed jobs**, not "Re-run all jobs", within 30 days.
GitHub keeps the digests of the finished builds that long. The job `publish` keeps a tag that it wrote before when it holds
the same digests, signs it, and goes on with the rest.

A new run, or "Re-run all jobs", refuses each tag that exists. So does the job `plan`, before any build. Then:

- A tag that is there and signed needs nothing. Start a new run with only the ids that have no tag yet. `plan` accepts this
  only when every other id is published.
- A tag that is there and **not signed** stops the print of the catalog: "is not signed by tools.yml on master". When the
  failed jobs can no longer start again, raise the `build` of that row, merge, and publish that id again. Leave the unsigned
  tag where it is. Never sign it by hand, move it or delete it.

To check a signature, with cosign 3 or later:

```bash
cosign verify ghcr.io/artyomsv/spire-tool-jdk@sha256:<digest> \
  --certificate-identity https://github.com/artyomsv/code-spire/.github/workflows/tools.yml@refs/heads/master \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

These images have no SBOM or provenance record beside them, unlike the release images: such a record is one more entry in
the image index, and the application reads that index.
