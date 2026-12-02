# Shared widgets and presentation vocabulary

**Before writing a new widget, check WIDGETS.md first.** Reuse the components and classes below;
check this before writing a new widget or replacing a screen. Copy a working screen's interaction
as well as its appearance: labels, empty states, pending-save lock-out and success feedback matter.

| Use | Shared vocabulary / helper | Working reference |
|---|---|---|
| Screen and list | `content`, `card`, `prov-head`, `prov-title`, `prov-note`, `prov-actions`; list first, Add opens the form | [RepositoryRegistryPage](../src/components/repositories/RepositoryRegistryPage.tsx), [SettingsWebhookRepos](../src/components/SettingsWebhookRepos.tsx) |
| Tables | `prov-scroll` wraps `prov-table`; `prov-name`, `prov-sub`, `nowrap` keep cells readable | [RepositoryRegistryPage](../src/components/repositories/RepositoryRegistryPage.tsx) |
| Forms | `field`, `field-hint`, `field-optional`, `field-check`, `field-row-2`, `field-sep`, `panel-body`; mark required/optional/automatic, retain native `required`, connect explanations with `aria-describedby` | [SourceForms](../src/components/repositories/factory/SourceForms.tsx), [RepositoryForm](../src/components/repositories/RepositoryForm.tsx) |
| Buttons | `btn` for the main action, `btn-ghost` for secondary actions, `prov-actions` for spacing; keep every control disabled during save, including Cancel | [SourceForms](../src/components/repositories/factory/SourceForms.tsx) |
| Work in progress | While a call is in flight the primary control's label becomes the present participle ("Approving…", "Registering…", "Saving…"), and a `role="status"` line says what is happening; a read sets `aria-busy` and announces itself. Static words, never an unbounded spinner. A disabled control with an unchanged label reads as a click that did nothing | [Approvals](../src/components/work-items/Approvals.tsx) |
| Text the system composed, not a record a person keeps | Say it was composed, and link where it came from, rather than rendering it as another ticket: an operator sent to edit that ticket would be editing something the decision no longer reads. Pair it with an explicit action that composes again | [WorkItemSteps](../src/components/work-items/WorkItemSteps.tsx), [DecisionEvidence](../src/components/work-items/DecisionEvidence.tsx) |
| A pool whose members can be exhausted | One row per member with its state as a chip, and only the action that state allows: a rate limit lifts by itself, a rejection needs a person. A write-only secret is entered in a side panel and never read back | [SettingsHarnessCredentials](../src/components/SettingsHarnessCredentials.tsx) |
| Coordinates a deployment can actually run | Offer them as selects built from what is configured (agent images) and enabled (catalogue models); keep an unusable choice visible but disabled with the reason on it, and keep a stored value that is no longer offered as a labelled option rather than dropping it | [BuildStep](../src/components/repositories/factory/BuildStep.tsx), [WorkItemPreparation](../src/components/work-items/WorkItemPreparation.tsx) |
| Later-than-the-call work | A control that only requests work (a scan) says so and names when the work happens; it never claims the work finished | [SourceStep](../src/components/repositories/factory/SourceStep.tsx) |
| Empty lists | `wh-empty`, `wh-empty-icon`, `wh-empty-title`, `wh-empty-text`; explain the next action | [SettingsWebhookRepos](../src/components/SettingsWebhookRepos.tsx), [WorkPolicies](../src/components/work-items/WorkPolicies.tsx) |
| Badges | `chips` groups `chip` states; names remain text or links, never badge-shaped buttons | [AccountsCells](../src/components/AccountsCells.tsx) |
| Identifiers and account pairs | `mono nowrap` for short coordinates; `serving-pair` vertically aligns role/account badges | [RepositoryAccountsCell](../src/components/repositories/RepositoryAccountsCell.tsx) |
| Webhook path | Preserve the heading “Webhook path”; `wh-url` truncates at 180px; copy exposes the full value | [SettingsWebhookRepos](../src/components/SettingsWebhookRepos.tsx) |
| Credential account choices | `accountOptionLabel(account)` produces name · type · role, including disabled state. Use in **every** native option or shared Select option, including repository roles | [accounts.ts](../src/components/accounts.ts), [SettingsContextProviders](../src/components/SettingsContextProviders.tsx) |
| Account metadata | `roleLabel`, `hostOf`, `scopeLabel`, `accountKind`; do not recreate role or unknown-value handling | [accounts.ts](../src/components/accounts.ts), [AccountsCells](../src/components/AccountsCells.tsx) |
| Person identity | `ActorPicker`, `actorLabel`; people are stable provider IDs with display metadata, distinct from credential accounts | [ActorPicker](../src/components/ActorPicker.tsx) |
| Select menu | Shared `Select` provides keyboard navigation, type-ahead and a portalled listbox. Native selects also use `field`; explain missing prerequisites and empty options | [Select](../src/components/Select.tsx), [SettingsContextProviders](../src/components/SettingsContextProviders.tsx) |
| Copyable values | `CopyField`, `CopyableValue`; avoid full URLs as button labels | [CopyField](../src/components/CopyField.tsx), [RepositoryDetail](../src/components/repositories/RepositoryDetail.tsx) |
| A code typed on another device | `HarnessSignInCode`: numbered steps in the order they are used, each with its one icon action — copy the code; copy the code and open the https page, copying first because a browser refuses a clipboard write once the new tab has focus. The status line says what was copied or how long is left | [HarnessSignInCode](../src/components/HarnessSignInCode.tsx) |
| Confirmation | `ConfirmDialog`; retain pending state and explicit action names | [ConfirmDialog](../src/components/ConfirmDialog.tsx) |
| Navigation | A visible icon with `ic`, size 16, alongside the page name — asserted for every rail entry, because Approvals shipped without one and read as unfinished | [App](../src/App.tsx) |
| **Create, edit or inspect one row** | `SidePanel`; a screen lists at full width, a panel beside it changes. Its form is a `fieldset` so `disabled` locks every control during a save. `tabs` splits a panel that does more than one job, and a tab's `marked` dot says it holds an unsaved change; `wide` suits a panel that carries a table. **Never open a second panel over a first**: editing a row it shows is a tab of the same panel (the repository panel's Settings tab) | [SidePanel](../src/components/SidePanel.tsx), [RepositoryRegistryPage](../src/components/repositories/RepositoryRegistryPage.tsx) |
| **Setup made of parts that depend on each other** | `FactoryStep` in an ordered list, under a one-sentence outcome that says what the parts do together or which part is missing first. Each part is changed in place in a locking `fieldset`, one at a time; the number is real order, never decoration | [RepositoryFactory](../src/components/repositories/factory/RepositoryFactory.tsx), [FactoryOutcome](../src/components/repositories/factory/FactoryOutcome.tsx) |
| A one-time secret | `WebhookSecretReveal`; centred and modal on purpose, because dismissing it by accident means rotating the secret. Name the events the forge must send | [WebhookSecretReveal](../src/components/repositories/WebhookSecretReveal.tsx) |
| A profile’s eight phase modes | `PhaseStrip` and `PhaseLegend`; colour says who decides — grey nobody, amber a person, green the machine. Eight chips in one cell could not be compared between rows | [PhaseStrip](../src/components/work-items/PhaseStrip.tsx), [WorkPolicies](../src/components/work-items/WorkPolicies.tsx) |
| Where a work item stands | `JourneyStrip` and `JourneyLegend`: done phases solid, the current phase by how it stands (waiting, blocked, running, stopped, failed), later phases by who decides them. Rules live in `workJourney.ts` so the list and the detail draw the same answer | [JourneyStrip](../src/components/work-items/JourneyStrip.tsx) |
| A list a person triages | Filter chips that carry their counts across every page, an `attn` band that counts what needs a person, the reason as a sentence and the one next action in the row. The list re-reads on a timer while visible, keeps its rows during a re-read, and says when it was last updated or that it is stale | [WorkItems](../src/components/work-items/WorkItems.tsx) |
| A decision someone must answer | `DecisionPanel` in a wide `SidePanel` beside the list it came from, addressed by `?decide=<id>` so a link opens it. It shows what the decision binds, what answering starts, how long it stays open and the other channels before offering Approve and Reject | [DecisionPanel](../src/components/work-items/DecisionPanel.tsx) |
| One item as its journey | `WorkItemSteps`: the `factory-step` list with three states a run adds (failed, stopped, later). Done steps carry proof from the current attempt only, the current step carries the reason and the actions, later steps say who decides them, and a finished journey keeps its actions below the list. A re-read keeps the item on screen so an open panel survives it | [WorkItemSteps](../src/components/work-items/WorkItemSteps.tsx) |
| Something waiting for the operator | `attn`; a banner above the list. Below it, an operator reported not finding it at all | [RepositoryRegistryPage](../src/components/repositories/RepositoryRegistryPage.tsx) |
| **A control and its explanation** | `SettingField`; the hint sits on an info control, **never as prose under the input** — six controls must not become six paragraphs | [SettingField](../src/components/SettingField.tsx), [CapSettings](../src/components/CapSettings.tsx) |
| Hover or focus explanation | `Tooltip`; portalled, so a card's `overflow: hidden` cannot clip it | [Tooltip](../src/components/Tooltip.tsx) |
| Compact review marks | A state a row already implies is an icon, never a second badge: `RespondingIcon`, `PrStateIcon` (open green, merged purple, closed red) and `ProviderIcon` (forge logo; an unknown forge keeps `—`). Each is a `role="img"` whose accessible name is its `Tooltip`, so the word is never lost. In a list row a mark is not a tab stop: the row is the keyboard stop, its accessible name (from its content) carries every mark's word, and while it has keyboard focus `RowFocusSummary` shows those words in one line under it (`.row:focus-visible .row-focus-summary`; `aria-hidden`, since the name already says them). Enter opens the detail where everything is in full. The detail header has no row, so it passes `tabIndex={0}` (`statusCell(r, 0)`, `<PrStateIcon tabIndex={0} />`) and a mark's tooltip opens on focus | [ReviewIcons](../src/components/ReviewIcons.tsx), [RowFocusSummary](../src/components/RowFocusSummary.tsx), [ReviewsList](../src/components/ReviewsList.tsx) |
| A review's status | In the list, `ReviewStatusIcon` (`listStatusCell`): one coloured icon per outcome (`outcomeOf`), green passed, red changes, failed and refused, blue suggestions, amber no result and skipped, muted waiting, cancelled, superseded and observed, a slow spin while reviewing (stopped by reduced motion). Its tooltip and accessible name are the full word, never a shortened one. Its `Record<OutcomeKey, …>` is exhaustive, so a new status does not compile until it has an icon. The review header keeps the word badge (`statusCell`, `outcomeBadge`), where there is room for it | [ReviewStatusIcon](../src/components/ReviewStatusIcon.tsx), [render.tsx](../src/render.tsx) |
| A count or a strip that drops its words | `miniPipeline`: segments only (no tab stops; the row's name includes the strip's), each naming its step and state on hover and in its `aria-label`, and the strip's `aria-label` saying what the dropped word said. `findCell`: one small badge per severity with open findings (`sevbadge sev-<slug>`, the findings card's slugs; its colour only as the tint and border, the number in the body text colour so it keeps 4.5:1, `sevbadge.contract.test.ts`; most severe first; at most three, then `+N` for the rest), the words (`7 open: 1 critical, 2 warnings, 4 suggestions; 4 new, 3 carried`, `findingsBreakdown`) in the group's tooltip, its `sr-only` text and the row's focus line; zero, or a row without `openBySeverity` (an older server), keeps the bare number. The severity helpers are `findingSeverities.ts` | [ReviewRowCells](../src/components/ReviewRowCells.tsx) |
| A cost | `CostText` with `reviewCost` or `runCost`: blue is a seat's API price (not spent); real spend is yellow above $5, orange above $20, red above $50. An unknown cost is only `—`; the reason is in the tooltip | [costDisplay](../src/costDisplay.ts), [CostText](../src/components/CostText.tsx) |

Styles live in [index.css](../src/index.css). A save must show the returned record in its list and
confirm success; errors retain the entered values. A derived value says what fills it and how to
change it. No choices means a reason and a next step, not a silent empty dropdown.

[settingsTables.contract.test.ts](../src/settingsTables.contract.test.ts) derives settings routes
and rendered child components before checking actual tables. [accountOptions.contract.test.ts](../src/accountOptions.contract.test.ts)
derives routed screens and children, identifies credential-account fields in ProviderView consumers,
and checks each native/shared Select option separately. A helper import alone cannot satisfy it.
Observed-person identity pickers have a different data model and do not use credential account labels.
Both guards assert that they discovered real controls before concluding. Preserve their production
mutation proofs when changing the source traversal or extracting components. Comment removal must
preserve quoted paths such as `/runs/*`, so a wildcard cannot hide later routes from either guard.

`settingsTables.contract.test.ts` also holds three conventions: every settings file with form controls
must use `SettingField` (a native control or the shared `Select` counts), except `FIELD_COMPONENTS` that are themselves one control; a settings screen must not render its own `<form>`; and create and edit
open in `SidePanel`, anchored to an edge, never a centred `modal-overlay`. That last rule asserts
the panel component and its stylesheet as well as the screens — reading the screens alone let a
mutation that gave `SidePanel` the centred overlay class pass every test, because the class lives
in the shared component and not in the screen. All are mutation-verified in place.

The field rule was first written for screens alone. When create and edit moved into side panels and
the Factory tab's step forms — none of which is a screen — it inspected nothing and still passed.
It now covers every rendered settings file and asserts it found real forms before concluding.

## The legacy list

`LEGACY_SCREENS` in that guard names screens written before these conventions. **It may shrink and
must never grow.** A third test fails if an entry no longer owes anything, so a fixed screen cannot
sit on the list — otherwise the list quietly becomes permission to stay broken. A new entry means a
new screen repeated a mistake these rules exist to prevent; fix the screen instead.

One exception is recorded: on 2026-09-15 three field groups of listed legacy forms were added
(`AccountCredentialFields`, `SettingsLlmModelRateFields`, `SettingsLlmModelDialectFields`). They
were always in that debt; the widened field rule is what first saw them. They leave with their forms.
