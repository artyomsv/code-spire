# Tools for each check: acceptance record

Each check command of a build can have tools of its own, for example a JDK and Maven. The run worker makes the image for it from
ready layers and runs the check there ([design](../superpowers/specs/2026-12-30-verify-tool-blocks-design.md), ADR-032 and ADR-046 amended
2027-01-01, pull request artyomsv/code-spire#854).

The checks ran on 2027-01-01 on the operator's machine, on Kubernetes and on Docker: parts 1 and 2 from 07:08 to 09:35 UTC, and part 3 from 14:18 to 15:01 UTC.
**They found one fault:** Maven 3.9 and
Yarn 4 did not use the proxy of a check. It is repaired, and the plain commands then passed on both.

**Part 3 used the published images and the catalog of its commit, unchanged.** That catalog named build 1 of the base. The release has build 2 (`debian13-2`), which no run of the app has used. In parts 1 and 2 the tool images were made on that machine. None was published at that time, and the catalog of the tested commits was
empty. Those two parts made the base and four tools with `deploy/tools/tools.sh` and the product's Dockerfiles, put them into a registry of its own, and put a
`check-tools.yaml` with their digests into the images of the services.

- **Code:** part 1 ran on commit `364201bf1`, and part 2 on `2741ae7ea`, which has the repair. Part 3 ran on `18b349639`, which names the published images. The images of the services were built on the machine. The whole setup was made again for part 2 and for part 3.
- **Cluster:** an own kind cluster, Kubernetes v1.37.0, Calico v3.31.0, one node, with the chart of the tested commit.
- **Docker:** one run worker on a Docker host of its own (`docker:29-dind`). It used the database, the broker and the orchestrator of the cluster, whose
  own run worker was stopped meanwhile.
- **Registries:** two `registry:3` over HTTPS. One held the product's images, and in parts 1 and 2 the blocks, with no login. The other one held the images of checks, with a login.
  Their certificates were from a test authority that was put into the Java trust store of the services, the node and the Docker host.
- **Forge:** a stand-in for the GitHub API with real git repositories behind it. No repository on GitHub was used.
- **The agent:** a stand-in, a script in the place of the Codex program. It calls no model, and it makes a good or a broken change as the ticket says.
- **The repositories:** two with Maven on JDK 21 (`TEST-maven`, `TEST-maven-2`) and one with Yarn 4 on Node 22 (`TEST-yarn`). Part 3 also had `TEST-tools`, for the other tools. Each had a list of hosts under
  "What it may open", preparation `composed`, and reviews and land switched off. The first check of each had no tools.
- **The tools:** JDK 21.0.13.1, Maven 3.9.16, Node 22.24.0 and Yarn 4.19.0. Part 3 ran the other eight too. All amd64.
- **The settings** were changed through the API, not on the screens.

## Part 1: commit `364201bf1`

From the third case on, the commands for Maven and Yarn carried the proxy settings by hand, because of the fault below.

| Check | Result | What was seen |
|---|---|---|
| The login of a registry | Passed | A wrong password gave `refused_login`, and the right one passed. |
| A wrong choice of tools | Passed | The save refused an unknown tool, and Maven without a JDK. |
| The image is made, saved and pulled (Kubernetes) | Passed | The run worker uploaded the image. The kubelet pulled it with the login, which the pull Secret names by host and path (`…/team/spire-check`). The check without tools ran in the agent image: it had `codex` and no `mvn`. The check with tools had `java` and `mvn`. |
| Plain `mvn -B -ntp test` and plain Yarn (Kubernetes) | **Failed** | The fault below. |
| Maven, good change (Kubernetes) | Passed | The check passed and the build was delivered. |
| The agent image beside the pull Secret | Passed | The agent image was removed from the node first. The kubelet pulled it again, from the registry with no login, while the pull Secret was there. |
| A second repository with the same tools, broken change | Passed | The check failed on the real test. The registry got 10 requests, all `HEAD`, and no upload. |
| Yarn, good and broken change (Kubernetes) | Passed | The first was delivered. The second failed on the real test (expected 5, actual -1). |
| The registry is off (Kubernetes) | Passed | `UNVERIFIED`, `check_image_unavailable`, 7 s after the verify began. No pod, no Secret and no claim of the verify was made. |
| Retry build after that | Passed | The registry was started again, and Retry build was pressed on the same gate (through the API). The check passed and the build was delivered. 10 `HEAD`, no upload. |
| Maven, good and broken change (Docker, registry selected) | Passed | The first was delivered, and the second failed on the real test. Both used the image that the cluster's worker had saved, so nothing was uploaded. |
| Yarn with no saved login (Docker) | Passed | The image was removed from the daemon first. The worker made it again and loaded it into the daemon, and the check ran in it by its image id. The registry for images of checks got no request. The build was delivered. |

**The login of the registry** was searched for in these places, and was in none of them: the YAML of every pod, the environment, mounts and files of each
container of a verify that was seen running, each `docker inspect`, the logs of the run worker and of the orchestrator, a full dump of
the database, and every `cs.run-*` topic (22 run commands; the login is encrypted there). The same search found it in a container that does hold it. The
pull Secret was there only while the checks pod was there.

At the end the run namespace held no pod and no Secret.

## Part 2: commit `2741ae7ea`, the plain commands

`mvn -B test`, and `yarn install --immutable && yarn test`, with nothing set by hand.

| | Kubernetes | Docker |
|---|---|---|
| Maven, good change | Passed, delivered | Passed, delivered |
| Maven, broken change | Failed on the real test | Failed on the real test |
| Yarn, good change | Passed, delivered | Passed, delivered |
| Yarn, broken change | Failed on the real test | Failed on the real test |

**corepack and Node's own `fetch`** were tried in a check of `TEST-yarn`, with Node 22.24.0 and corepack 0.37.0. Both failed as they are. With
`NODE_USE_ENV_PROXY=1` both worked. `localhost` and `127.0.0.1` stayed direct, but `http://[::1]` went to the proxy and failed. So this variable is not set for
every check, and deploy/README.md says when to use it. The tools of this catalog need no corepack.

## Part 3: commit `18b349639`, the published images

`check-tools.yaml` in the orchestrator's image was byte for byte the one of that commit. The run worker copied the tools from GHCR with no login. The commands were plain, and nothing was
set by hand. The cases ran on Kubernetes first, with the run worker from the chart. Then a run worker on a Docker host of its own took its place, with no registry selected.

| | Kubernetes, registry selected | Docker, no registry |
|---|---|---|
| `mvn -B test`, JDK 21 and Maven 3.9, good change | Passed, delivered | Passed, delivered |
| The same, broken change | Failed on the real test | Failed on the real test |
| `yarn install --immutable && yarn test`, Node 22 and Yarn 4, good change | Passed, delivered | Passed, delivered |
| The same, broken change | Failed on the real test | Failed on the real test |
| The check without tools beside them | Agent image: `codex`, no `mvn`, no `java` | The same |
| The digests in the preparation | All in the catalog | All in the catalog |
| The second verify with the same tools | 17 `HEAD`, no upload | No second load, the same image id |

**A person approves these images.** In `TEST-tools` the plan waited for an approval, which was given through the API. What the approved gate holds is equal to the hash of the
preparation, and that preparation holds the digests.

**The other eight tools** each ran once, on Kubernetes, on good code, in one verify of four checks:

| Tools | What the check did |
|---|---|
| JDK 17.0.21.1 and Gradle 8.14.9 | `gradle clean test`: 2 tests, which also check the number of the JDK |
| JDK 25.0.5.1 and Gradle 9.9.4 | The same |
| GraalVM CE 21.0.2 and Kotlin 2.5.0 | Compiled one file and ran it |
| Node 24.24.0 and pnpm 12.31.0 | An install from the lock file, and 2 tests |

That verify passed and the build was delivered. It took 6 min 12 s, and it made all four images.

This part found no fault. The commits of the pull request after `18b349639`, up to this record, changed screens, two fault sentences in the catalog, tests and documents. They changed no digest and no Java code of the services.

## What the proof found

1. **Maven 3.9 and Yarn 4 did not use the proxy of a check.** With a list of hosts, both went straight to the internet. Maven ended with "Connect timed out", and
   Yarn after 555 s. They do not read the variables that the run worker set. The code showed the same gap for an agent behind a proxy, and in the release
   v0.9.4. Repaired in
   `2741ae7ea`, and seen working in part 2 for the checks.
2. **The repair made Maven noisy:** 224 warnings in one small build. And Maven 4 does not know the option. So there are four options since `f9b60e662`. They were measured by hand, each time with an empty
   local repository, behind the product's proxy image on a closed network:

   | Maven | Without the options | With all four | A host that is not on the list |
   |---|---|---|---|
   | 3.8.9 | passes | passes, no warning | not hidden: status 403 |
   | 3.9.16 | fails | passes, no warning | not hidden: status 403 |
   | 4.0.0-rc-7 | fails | passes, with no warning about the options | not hidden: status 403 |

   In part 3 plain Maven 3.9.16 ran with all four in real checks, on Kubernetes and on Docker. The other two versions ran only by hand.

## What this does not prove

- **The eight other tools on Docker or on broken code.** They ran once each, on Kubernetes, on good code.
- **A native image made with GraalVM.** Only its JDK was used.
- **Kubernetes and Docker at the same moment.** They ran one after the other.
- **The search for the login with the published images.** Parts 1 and 2 did it, on older commits. Part 3 did not do it again.
- **arm64.** Every image and every check was amd64.
- **`spired.dev`, the home cluster, or a cluster with more than one node.**
- **A registry of a real vendor for the images of checks** (GHCR, Docker Hub, ECR and others). The tools were only read from GHCR.
- **A private agent image beside checks with tools,** and a kubelet that refuses the login for another image on that registry. The agent image needed no login here.
- **The screens.** The picker, the plan decision, the verify step and the page Image registries were not used. Every choice and answer went through the API.
- **On Docker:** a registry that is off, and a worker that saves a new image in the registry.
- **"What it may open"** with Off, Open or no choice.
- **Several run workers,** an old one beside a new one, and a stop or a cancel while an image is made.
- **An agent that runs Maven or Yarn** behind the proxy. The agent was a script.
- **GitHub, a model, a review and land.**

## What stays on the operator's machine

No cluster, container, volume, network or image with the name of this proof is left. That was looked at after part 3. The raw notes and the scripts are in folders that git ignores.
