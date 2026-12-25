import type { BuildOptions, HarnessModel, HarnessModels, Preparation } from './buildDefaultsApi';

/** The part of the build setup that decides which images its model must run in. */
interface Setup { harness: string; toolchain: string; preparation: Preparation }

/** The models both images run, each with the levels both offer. The specification and plan run in `own`, the builds in `chosen`. */
function runByBoth(chosen: HarnessModels, own: HarnessModels | undefined): HarnessModels {
  if (chosen.status !== 'OK' || !own) return chosen;
  // Nobody knows what the harness's own image runs, so the save lets a model through and refuses a level.
  const inOwn = (model: HarnessModel): HarnessModel | undefined =>
    own.status === 'OK' ? own.offered.find(other => other.slug === model.slug) : { ...model, efforts: [] };
  return { ...chosen, offered: chosen.offered.flatMap(model => {
    const other = inOwn(model);
    return other ? [{ ...model, efforts: model.efforts.filter(level => other.efforts.includes(level)) }] : [];
  }) };
}

/**
 * The models a build setup may choose: the ones its agent image runs, because another image may hold another version of
 * the harness. An older server names only the harness's own list, which is then shown as before.
 */
export function imageModels(options: BuildOptions | undefined, setup: Setup): HarnessModels | undefined {
  const own = options?.models?.[setup.harness];
  if (!setup.toolchain) return own;
  const chosen = options?.toolchainModels?.[setup.harness]?.[setup.toolchain];
  if (!chosen) return own;
  return setup.preparation === 'generated' ? runByBoth(chosen, own) : chosen;
}
