import { expect, it } from 'vitest';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve, relative } from 'node:path';
import { withoutBlockComments } from './test/sourceText';

const src = join(process.cwd(), 'src');
function read(file: string) {
  const text = readFileSync(file, 'utf8');
  expect(text.length, `Source was read: ${file}`).toBeGreaterThan(0);
  return withoutBlockComments(text);
}
function imports(text: string, file: string) {
  const paths = new Map<string, string>();
  for (const match of text.matchAll(/import\s+([\s\S]*?)\s+from\s+['"]([^'"]+)['"]/g)) {
    if (!match[2].startsWith('.')) continue;
    const base = resolve(dirname(file), match[2]);
    const target = [base + '.tsx', join(base, 'index.tsx')].find(existsSync);
    if (!target) continue;
    for (const name of match[1].matchAll(/\b[A-Z]\w*\b/g)) paths.set(name[0], target);
  }
  return paths;
}
function tableSources(file: string, visited = new Set<string>()): Map<string, string[]> {
  const found = new Map<string, string[]>();
  if (visited.has(file)) return found;
  visited.add(file);
  const text = read(file);
  const tables = [...text.matchAll(/<table\b[^>]*>/g)].map(match => match[0]);
  if (tables.length) found.set(file, tables);
  const dependencies = imports(text, file);
  // Follow rendered components, not every import: webhookPath is a helper, not another screen.
  for (const match of text.matchAll(/<([A-Z]\w*)\b/g)) {
    const target = dependencies.get(match[1]);
    if (target) for (const [path, values] of tableSources(target, visited)) found.set(path, values);
  }
  return found;
}

/** Every file reachable by rendering a settings route, so a guard cannot be dodged by extraction. */
function screenFiles(): Map<string, string> {
  const app = join(src, 'App.tsx');
  const text = read(app), dependencies = imports(text, app);
  const routes = [...text.matchAll(/<Route\b[^>]*?path="(\/settings\/[^"\s]+)"\s+element=\{\s*(?:configure\(\s*)?<([A-Z]\w*)\b/g)];
  expect(routes.length, 'The guard must derive settings routes from App.tsx').toBeGreaterThan(0);
  const files = new Map<string, string>();
  const walk = (file: string) => {
    if (files.has(file)) return;
    const body = read(file);
    files.set(file, body);
    const deps = imports(body, file);
    for (const match of body.matchAll(/<([A-Z]\w*)\b/g)) {
      const target = deps.get(match[1]);
      if (target) walk(target);
    }
  };
  for (const [, , component] of routes) {
    if (component === 'RedirectKeepingQuery') continue;
    const target = dependencies.get(component);
    if (target) walk(target);
  }
  expect(files.size, 'At least one settings screen must be inspected').toBeGreaterThan(0);
  return files;
}

/** A screen owns a page-level panel. Only screens can host an overlay of their own. */
const isScreen = (body: string) => /className="(card|content)\b/.test(body);

/**
 * Components that ARE one control, and belong inside a SettingField rather than containing one.
 * The field rule used to apply to screens only; once create and edit moved into side panels and
 * step forms, no non-legacy screen held a control and the rule checked nothing while passing.
 */
// Select.tsx is the shared select itself: it renders the control, it is not a settings form.
// CheckRow.tsx is one line of the "Checks" list: CheckList's heading and note are its label and explanation, once for
// all lines, and each command input is named "Command <number>".
const FIELD_COMPONENTS = ['AutoTextarea.tsx', 'ActorPicker.tsx', 'PromptScopePicker.tsx', 'Select.tsx', 'CheckRow.tsx'];
const fieldComponent = (file: string) => FIELD_COMPONENTS.some(name => file.endsWith(name));

/**
 * Screens written before these conventions. The list may shrink and must never grow — a new entry
 * means a new screen repeated a mistake these rules exist to stop. Recorded 2026-09-14.
 */
const LEGACY_SCREENS = [
  'ProviderFormModal.tsx', 'SettingsWebhookRepos.tsx',
  'SettingsLlmModelForm.tsx', 'SettingsContextProviders.tsx',
  // Field groups of the legacy forms above. They were always in the same debt; the field rule only
  // saw them once it stopped being limited to screens (2026-09-15). They leave with their forms.
  'AccountCredentialFields.tsx', 'SettingsLlmModelRateFields.tsx', 'SettingsLlmModelDialectFields.tsx',
];
const legacy = (file: string) => LEGACY_SCREENS.some(name => file.endsWith(name));

/**
 * Controls that need a label and an explanation. A checkbox states its own text beside it. The shared Select counts
 * as a control too: it once let a settings field skip SettingField unseen, as only native tags were recognised.
 */
const controlsIn = (body: string) => [...body.matchAll(/<(input|select|textarea|Select)\b[^>]*>/g)]
  .filter(match => !/type="checkbox"/.test(match[0]));

/** Each convention a settings file must meet, as one verdict per rule. */
function owed(body: string, file = '') {
  return {
    field: !fieldComponent(file) && controlsIn(body).length > 0 && !/\bSettingField\b/.test(body),
    form: /<form\b/.test(body),
    centred: isScreen(body) && /className="modal-overlay"/.test(body),
  };
}
const offenders = (rule: keyof ReturnType<typeof owed>) => [...screenFiles()]
  .filter(([file, body]) => !legacy(file) && owed(body, file)[rule])
  .map(([file]) => relative(src, file));

it('carries every settings control on a SettingField, not a hand-rolled label', () => {
  const inspected = [...screenFiles()].filter(([file, body]) => !legacy(file) && !fieldComponent(file) && controlsIn(body).length > 0);
  // Not vacuous: this rule once passed while inspecting nothing at all.
  expect(inspected.length, 'The field rule must find current settings forms to inspect').toBeGreaterThan(3);
  // Verified by mutation: replace PresetForm's SettingField with a bare label, leaving its select
  // intact — this fails. A file that renders only checkboxes is not required to import it.
  expect(offenders('field'), 'A settings form with controls must use SettingField').toEqual([]);
  // The shared Select is seen: these two hold only a Select (no native control), so dropping Select from controlsIn
  // fails this; giving either a bare label instead of SettingField fails the rule above.
  for (const name of ['SettingsLlmDefaultModel.tsx', 'LlmMakeDefaultDialog.tsx']) {
    expect(inspected.some(([file]) => file.endsWith(name)), `${name} is inspected by the field rule`).toBe(true);
  }
});

it('changes things in a side panel rather than a form inline on the screen', () => {
  // SidePanel owns create and edit, so a settings screen renders no <form> of its own. Verified by
  // mutation: wrap RepositoryForm's fields back in a bare <form> — this fails.
  expect(offenders('form'), 'A settings screen must not render its own <form>; use SidePanel').toEqual([]);
});

it('opens create and edit beside the list, not in a centred dialog over it', () => {
  // A screen must not roll its own overlay. Verified by mutation: give the Profiles screen an inline
  // modal-overlay div — this fails.
  expect(offenders('centred'), 'A settings screen must use SidePanel, not an overlay of its own').toEqual([]);

  // ...and the shared panel must actually be anchored to an edge. The class alone proves nothing:
  // the earlier version of this rule read only the screens, and swapping SidePanel's own overlay
  // class for the centred one passed every test. Both halves are needed, so both are asserted.
  const panel = read(join(src, 'components', 'SidePanel.tsx'));
  expect(panel, 'SidePanel anchors to the side').toContain('className="panel-overlay"');
  expect(panel, 'SidePanel is not a centred dialog').not.toContain('modal-overlay');
  const styles = readFileSync(join(src, 'index.css'), 'utf8');
  expect(styles.length, 'The stylesheet was read').toBeGreaterThan(0);
  const overlay = /\.panel-overlay \{([^}]*)\}/.exec(styles);
  expect(overlay?.[1], 'index.css defines .panel-overlay').toBeDefined();
  // Verified by mutation: change this to `place-items: center` — this fails.
  expect(overlay![1], '.panel-overlay pins the panel to an edge, it does not centre it').toContain('justify-content: flex-end');
});

it('keeps the legacy list honest: every entry is still reachable and still in debt', () => {
  const files = screenFiles();
  for (const name of LEGACY_SCREENS) {
    const entry = [...files].find(([file]) => file.endsWith(name));
    expect(entry, `${name} is still a reachable settings screen; drop it from the list if it is gone`).toBeDefined();
    // A fixed screen must leave the list, or the list quietly becomes permission to stay broken.
    expect(Object.values(owed(entry![1], entry![0])).some(Boolean),
      `${name} now meets the conventions; remove it from LEGACY_SCREENS`).toBe(true);
  }
});

it('uses the shared table vocabulary on every settings route and its rendered children', () => {
  const app = join(src, 'App.tsx');
  const text = read(app), dependencies = imports(text, app);
  const routes = [...text.matchAll(/<Route\b[^>]*?path="(\/settings\/[^"\s]+)"\s+element=\{\s*(?:configure\(\s*)?<([A-Z]\w*)\b/g)];
  expect(routes.length, 'The guard must derive settings routes from App.tsx').toBeGreaterThan(0);
  const tables = new Map<string, string[]>();
  for (const [, route, component] of routes) {
    if (component === 'RedirectKeepingQuery') continue; // A redirect renders no settings screen.
    const target = dependencies.get(component);
    expect(target, `${route} has a readable screen import`).toBeDefined();
    for (const [file, values] of tableSources(target!)) tables.set(file, values);
  }
  expect(tables.size, 'At least one actual table must be checked').toBeGreaterThan(0);
  const unstyled = [...tables].flatMap(([file, tags]) => tags
    .filter(tag => !/className="[^"]*\bprov-table\b[^"]*"/.test(tag))
    .map(() => relative(src, file)));
  // Verified by mutation: remove prov-table from RepositoryRegistryPage, leaving its table intact.
  // WorkPolicies is independently killed too: quoted /runs/* must not hide the following route.
  expect(unstyled, 'Every settings table must use prov-table, including extracted child components').toEqual([]);
});
