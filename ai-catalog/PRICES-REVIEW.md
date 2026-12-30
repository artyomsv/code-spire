# Prices to check before this branch is pushed

Every figure in `v1/catalog.yaml` was read on 2026-11-20 from the vendor page named in its row, and
converted to millicents per 1M tokens ($1.00 = 100000). Check each row against the page, then delete
this file in the commit after the check.

## Read from

- Anthropic prices: https://platform.claude.com/docs/en/about-claude/pricing ("Model pricing" table).
- Anthropic limits and capabilities: https://platform.claude.com/docs/en/about-claude/models/overview
  ("1M tokens" context, "128K tokens" max output, "All current models support text and image input, text
  output, multilingual capabilities, vision, and tool use"); structured outputs from the `supportedModels`
  list of https://platform.claude.com/docs/en/build-with-claude/structured-outputs.
- Anthropic thinking billing: https://platform.claude.com/docs/en/build-with-claude/thinking-steering-and-cost,
  "Tokens Claude uses while thinking (billed as output tokens)", so `reasoning` = `output`.
- OpenAI prices: https://developers.openai.com/api/docs/pricing (Standard, short context ≤272K input).
- OpenAI limits and capabilities: https://developers.openai.com/api/docs/models/<id> (1,050,000 context,
  128,000 max output, "text, image" input, function calling and structured outputs listed).
- OpenAI reasoning billing: https://developers.openai.com/api/docs/guides/reasoning, "are billed as output
  tokens", so `reasoning` = `output`. The row's `sourceUrl` stays the pricing page.

## Decisions to confirm

1. **Long-context tiers are not modelled.** OpenAI prices >272K input at 2x input and cache, 1.5x output;
   Claude Haiku 5.5 prices prompts >100,000 tokens higher ($0.50 in, $2.50 out, $0.05 cache read, $0.625 5m
   write, $1 1h write). The ledger has one rate per type, so those calls are under-charged. Decided on
   2026-11-20: keep the base rates; the gap is recorded in docs/UNVERIFIED.md and ai-catalog/README.md.
2. **OpenAI cache writes.** The page lists "Short context 30m write" and "12h write". `cacheWrite` holds the
   30m price; the 12h price has no field (`cacheWrite1h` is a 1-hour price). gpt-5.5 and gpt-5.4 show "-",
   so CACHE_WRITE is unpriced for them and a Codex build on them is refused `model_pricing_incomplete` until
   a manual model or a later catalog change prices it.
3. **GPT-5.6 Sol is promotional:** "GPT-5.6 Sol's promotional pricing is available until November 30, 2026."
   Its row needs a new price and `observedAt` after that date.
4. **Request settings (`api`)** are set from the vendors' API reference pages; see "Request settings" below.
5. **Left out:** `gpt-daybreak-blue-latest`, `gpt-daybreak-red-latest` and `codex-auto-review` (in the Codex
   image's list, not on the pricing page). No Gemini model (the first ones were added 2026-12-07, below).
6. **Aliases** come from the model pages: `gpt-5.6` ("The `gpt-5.6` alias routes requests to GPT-5.6 Sol."),
   `gpt-5.5-2026-04-23` and `gpt-5.4-2026-03-05` (each page's default snapshot).
7. Anthropic's "1M tokens" is written as 1000000 and "128K tokens" as 128000.

## Names, lifecycle and capabilities

| Model(s) | Field | Value | Stated on the page | Page |
|---|---|---|---|---|
| claude-fable-5-2, claude-opus-5-5, claude-sonnet-5-5, claude-haiku-5-5 | displayName | Claude Fable 5.2, Claude Opus 5.5, Claude Sonnet 5.5, Claude Haiku 5.5 | the "Latest models" table's header row | https://platform.claude.com/docs/en/about-claude/models/overview |
| the four Claude models | lifecycle.status | ACTIVE | listed under "## Latest models"; retirement "Not sooner than" a 2027 date for each | https://platform.claude.com/docs/en/about-claude/models/overview |
| the four Claude models | capabilities.promptCache | true | each has "Cache hits and refreshes" and cache-write prices in the "Model pricing" table | https://platform.claude.com/docs/en/about-claude/pricing |
| the four Claude models | capabilities.tools, imageInput | true | "All current models support text and image input, text output, multilingual capabilities, vision, and tool use." | https://platform.claude.com/docs/en/about-claude/models/overview |
| the four Claude models | capabilities.structuredOutput | true | listed in the page's `supportedModels` | https://platform.claude.com/docs/en/build-with-claude/structured-outputs |
| gpt-6-astra … gpt-5.4 | displayName | GPT-6 Astra, GPT-6 Sol, GPT-6 Luna, GPT-5.6 Sol, GPT-5.6 Terra, GPT-5.6 Luna, GPT-5.5, GPT-5.4 | each model page's title | https://developers.openai.com/api/docs/models/<id> |
| the eight OpenAI models | capabilities.promptCache | true | "prompt_caching" under "Supported features", and a "Cached input" price | https://developers.openai.com/api/docs/models/<id> |
| the eight OpenAI models | capabilities.tools, structuredOutput, imageInput | true | function calling and structured outputs under "Supported features"; "Input modalities: text, image" | https://developers.openai.com/api/docs/models/<id> |
| the eight OpenAI models | lifecycle.status | ACTIVE | **Not stated.** No page says current, latest, legacy or deprecated. The schema requires a status, so ACTIVE (not retired) is written on the evidence that each is on the current pricing page with no deprecation note. gpt-6-sol's page says "See GPT-6.1 Sol for the newer Sol model." Confirm or change. **Operator decision 2026-11-20: gpt-6-sol is DEPRECATED** (successor left null: GPT-6.1 Sol is not in the catalog and its model id is not sourced). | https://developers.openai.com/api/docs/pricing |

**claude-fable-5-2 cache read, re-checked.** The row reads "| Claude Fable 5.2 | $8 / MTok | $10 / MTok | $16 / MTok |
$0.20 / MTok<sup>1</sup> | $40 / MTok |" (columns: base input, 5m cache writes, 1h cache writes, cache hits and
refreshes, output), and footnote 1 reads "Cache hits and refreshes on Claude Fable 5.2, Claude Mythos 5.2, Claude Fable
5.1, and Claude Mythos 5.1 are priced at 0.025x the base input price." 0.025 × $8 = $0.20, so the figure equals Opus
5.5's ($0.05 × $4) by the page's own multipliers.

## Request settings

What the review worker sends (`spire-llm`, `LangChain4jLlmProvider`): for `openai` it calls Chat Completions and
puts the output cap on `max_tokens` (MAX_TOKENS) or `max_completion_tokens` (MAX_COMPLETION_TOKENS), sends
`temperature` only when `temperature: true` (and retries once without it if the vendor rejects it), and sends
`reasoning_effort` when it is not null. For `anthropic` it calls the Messages API natively: it always sends
`max_tokens`, sends `temperature` only when `temperature: true`, and ignores `reasoningEffort`.

| Model(s) | Field | Value | Stated on the page | Page |
|---|---|---|---|---|
| all OpenAI | outputTokenParam | MAX_COMPLETION_TOKENS | `max_tokens`: "This value is now deprecated in favor of `max_completion_tokens`, and is not compatible with o-series models." | https://developers.openai.com/api/docs/api-reference/chat/create |
| all OpenAI | temperature | true | `temperature: optional number or null (default: 1)`, "What sampling temperature to use, between 0 and 2." No restriction names these models. | https://developers.openai.com/api/docs/api-reference/chat/create |
| all OpenAI | reasoningEffort | null | "Not all reasoning models support every value." Supported values differ per model (gpt-6-astra has no `none`; gpt-5.4 defaults to `none`), so nothing is sent and each model's default applies. | https://developers.openai.com/api/docs/models/<id>, https://developers.openai.com/api/docs/guides/reasoning |
| all Anthropic | outputTokenParam | MAX_TOKENS | `max_tokens`: "The maximum number of tokens to generate before stopping." (the native client always sends it) | https://platform.claude.com/docs/en/api/messages/create |
| claude-opus-5-5 | temperature | false | "Omit `temperature`, `top_p`, and `top_k`. Use prompting to guide the model's behavior." | https://platform.claude.com/docs/en/models/opus-5-5/migration-guide |
| claude-fable-5-2 | temperature | false | "Omit `temperature`, `top_p`, and `top_k`, as on Claude Fable 5.1." | https://platform.claude.com/docs/en/models/fable-5-2/migration-guide |
| claude-sonnet-5-5 | temperature | false | "Remove `temperature`, `top_p`, and `top_k`." | https://platform.claude.com/docs/en/models/sonnet-5-5/migration-guide |
| claude-haiku-5-5 | temperature | false | "On Claude Haiku 5.5, omit `temperature`, `top_p`, and `top_k`" | https://platform.claude.com/docs/en/models/haiku-5-5/migration-guide |
| all Anthropic | reasoningEffort | null | The Messages API's control is `output_config.effort` ("Valid values are `low`, `medium`, `high`, `xhigh`, or `max`."); the review worker does not send it, so a value here would do nothing. | https://platform.claude.com/docs/en/api/messages/create |

Mismatches found, not fixed here: the review worker cannot send Anthropic's `output_config.effort`, and the
catalog's `reasoningEffort` accepts only low, medium and high although both vendors document more levels.

## Harness thinking levels

Read and measured 2026-12-14. `harness.efforts` is what Claude Code may run the model at; `harness.defaultEffort` is
what it sends when no level is chosen.

| Model(s) | Field | Value | Stated on the page | Page |
|---|---|---|---|---|
| claude-opus-5-5, claude-sonnet-5-5, claude-haiku-5-5, claude-fable-5-2 | efforts | low, medium, high, xhigh, max | each model "supports all five effort levels" | https://platform.claude.com/docs/en/build-with-claude/effort |
| claude-opus-5-5, claude-sonnet-5-5, claude-haiku-5-5, claude-fable-5-2 | defaultEffort | medium | measured, see below | none |

The defaults are the CLI's, not the API's: the pinned Claude Code 2.1.319, run with the adapter's flags against a local
fake API, sent `output_config.effort` `medium` for the first three models and `high` for Claude Fable 5.2 when given no
`--effort`. The effort page gives `high` as the API's default for Claude Sonnet 5.5. A CLI upgrade may change a default:
measure it again then.

Re-measured 2026-12-15 on Claude Code 2.1.345, the same way: `medium` for all four models. Claude Fable 5.2 moved
from `high` to `medium`; 2.1.319 did not know that model (it logged `claude-code:unrecognized_model`), and 2.1.345 does.
An install still on the 2.1.319 image shows `medium` as Fable's default while its CLI sends `high`.

## Every price

| Model | Field | As quoted | Millicents / 1M | Page |
|---|---|---|---|---|
| claude-fable-5-2 | input | $8 | 800000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-fable-5-2 | output | $40 | 4000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-fable-5-2 | cacheRead | $0.20 | 20000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-fable-5-2 | cacheWrite | $10 | 1000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-fable-5-2 | cacheWrite1h | $16 | 1600000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-fable-5-2 | reasoning | $40 | 4000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | input | $4 | 400000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | output | $20 | 2000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | cacheRead | $0.20 | 20000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | cacheWrite | $5 | 500000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | cacheWrite1h | $8 | 800000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-5 | reasoning | $20 | 2000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | input | $2 | 200000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | output | $10 | 1000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | cacheRead | $0.10 | 10000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | cacheWrite | $2.50 | 250000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | cacheWrite1h | $4 | 400000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-5 | reasoning | $10 | 1000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | input | $0.10 | 10000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | output | $0.50 | 50000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | cacheRead | $0.01 | 1000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | cacheWrite | $0.125 | 12500 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | cacheWrite1h | $0.20 | 20000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-haiku-5-5 | reasoning | $0.50 | 50000 | https://platform.claude.com/docs/en/about-claude/pricing |
| gpt-6-astra | input | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-astra | output | $50.00 | 5000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-astra | cacheRead | $1.00 | 100000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-astra | cacheWrite | $12.50 | 1250000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-astra | reasoning | $50.00 | 5000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-sol | input | $2.00 | 200000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-sol | output | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-sol | cacheRead | $0.20 | 20000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-sol | cacheWrite | $2.50 | 250000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-sol | reasoning | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-luna | input | $0.10 | 10000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-luna | output | $0.50 | 50000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-luna | cacheRead | $0.01 | 1000 | https://developers.openai.com/api/docs/pricing |
| gpt-6-luna | cacheWrite | $0.125 | 12500 | https://developers.openai.com/api/docs/pricing |
| gpt-6-luna | reasoning | $0.50 | 50000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | input | $4.00 | 400000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | output | $20.00 | 2000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | cacheRead | $0.40 | 40000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | cacheWrite | $5.00 | 500000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | reasoning | $20.00 | 2000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-terra | input | $2.00 | 200000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-terra | output | $12.00 | 1200000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-terra | cacheRead | $0.20 | 20000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-terra | cacheWrite | $2.50 | 250000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-terra | reasoning | $12.00 | 1200000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-luna | input | $0.20 | 20000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-luna | output | $1.20 | 120000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-luna | cacheRead | $0.02 | 2000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-luna | cacheWrite | $0.25 | 25000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-luna | reasoning | $1.20 | 120000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.5 | input | $5.00 | 500000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.5 | output | $30.00 | 3000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.5 | cacheRead | $0.50 | 50000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.5 | reasoning | $30.00 | 3000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.4 | input | $2.50 | 250000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.4 | output | $15.00 | 1500000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.4 | cacheRead | $0.25 | 25000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.4 | reasoning | $15.00 | 1500000 | https://developers.openai.com/api/docs/pricing |

## Added 2026-12-07

Read on 2026-12-07 from the pages named in each row. Prices are Standard tier, short context; converted to millicents
per 1M tokens ($1.00 = 100000).

### Read from

- OpenAI prices: https://developers.openai.com/api/docs/pricing. The four new models also have a long-context rate
  (>272K input: 2x input and cache, 1.5x output); not modelled, as before.
- OpenAI limits, capabilities, lifecycle: https://developers.openai.com/api/docs/models/gpt-6.2-astra, …/gpt-6.2-sol,
  …/gpt-6.1-sol, …/gpt-6.1-terra. Each page: "1,050,000 context window", "128,000 max output tokens", input "text,
  image", features streaming, structured_outputs, function_calling, image_input, prompt_caching, Chat Completions
  "Supported". "Latest" on 6.2 Astra, 6.2 Sol and 6.1 Terra; no deprecation note on any. Only the model id is listed
  as a snapshot, so `aliases` is empty.
- OpenAI reasoning billing: https://developers.openai.com/api/docs/guides/reasoning, "billed as output tokens".
- Gemini prices: https://aistudio.google.com/docs/pricing (Google moved its docs from ai.google.dev; the old URLs
  redirect here). The output price is "including thinking tokens", so `reasoning` = `output`.
- Gemini limits and capabilities: https://aistudio.google.com/docs/models/gemini-4-carbon, …/gemini-4-neon,
  …/gemini-4-hydrogen. Inputs "Text, Image, Video, Audio, and Documents"; 1,048,576 "unified input and output token
  limit"; max output 65,536 for a synchronous call (up to 1,048,576 only with long decode in the background);
  function calling and structured outputs "Supported"; caching "Supported (Implicit only)"; "Stable".
- Gemini caching: https://aistudio.google.com/docs/caching, "You pay no storage fees and no cache-write surcharges";
  "all Gemini 4 models support implicit caching only". So `CACHE_WRITE` is `notBilled` and the caching price is
  `cacheRead`.

### Decisions to confirm

1. **gpt-6-sol's successor is gpt-6.1-sol.** Its page says "See GPT-6.1 Sol for the newer Sol model", and gpt-6.1-sol
   is now in the catalog.
2. **Left out:** `claude-mythos-5-2` (limited availability), `gemini-4-argon` (deprecated: from 2026-12-15 its calls
   go to `gemini-4-carbon` at Carbon's rates), older Gemini 3.x models, and older OpenAI and Claude models that were
   already out of the catalog.
3. **Gemini 4 thinking** is on by default and cannot be switched off (lowest level `low`); the review worker does
   not send a thinking level to Gemini, so `reasoningEffort` is null.

### Request settings

What the review worker sends for `gemini` (`spire-llm`, `LangChain4jLlmProvider.gemini`): the native Gemini API through
`GoogleAiGeminiChatModel`, always with an output cap (`maxOutputTokens`), with `temperature` only when
`temperature: true`, and no thinking level.

| Model(s) | Field | Value | Stated on the page | Page |
|---|---|---|---|---|
| the four new OpenAI models | outputTokenParam, temperature, reasoningEffort | MAX_COMPLETION_TOKENS, true, null | as for the other OpenAI models (above); no model page mentions temperature. 6.2 Astra and 6.2 Sol reject effort `none`, 6.1 Sol supports low to max (default medium), 6.1 Terra none to max (default medium), so nothing is sent | https://developers.openai.com/api/docs/models/<id>, https://developers.openai.com/api/docs/guides/reasoning |
| gemini-4-carbon | temperature | false | "Remove `temperature`, `top_p`, and `top_k` from your requests. If provided, they are ignored." | https://aistudio.google.com/docs/whats-new-gemini-4-carbon |
| gemini-4-neon, gemini-4-hydrogen | temperature | false | "Remove `temperature`, `top_p`, and `top_k` from requests. The server ignores in-range custom values if sent. Out-of-range values return a `400` validation error." | https://aistudio.google.com/docs/whats-new-gemini-4-neon, https://aistudio.google.com/docs/whats-new-gemini-4-hydrogen |
| the three Gemini models | outputTokenParam | MAX_TOKENS | the native client always sends `maxOutputTokens`; the field names the cap's kind, not the wire name | https://aistudio.google.com/docs/thinking |

### Every price

| Model | Field | As quoted | Millicents / 1M | Page |
|---|---|---|---|---|
| gpt-6.2-astra | input | $8.00 | 800000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-astra | output | $40.00 | 4000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-astra | cacheRead | $0.40 | 40000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-astra | cacheWrite | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-astra | reasoning | $40.00 | 4000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-sol | input | $2.00 | 200000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-sol | output | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-sol | cacheRead | $0.10 | 10000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-sol | cacheWrite | $2.50 | 250000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.2-sol | reasoning | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-sol | input | $2.00 | 200000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-sol | output | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-sol | cacheRead | $0.10 | 10000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-sol | cacheWrite | $2.50 | 250000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-sol | reasoning | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-terra | input | $1.00 | 100000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-terra | output | $5.00 | 500000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-terra | cacheRead | $0.05 | 5000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-terra | cacheWrite | $1.25 | 125000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.1-terra | reasoning | $5.00 | 500000 | https://developers.openai.com/api/docs/pricing |
| gemini-4-carbon | input | $4.00 | 400000 | https://aistudio.google.com/docs/pricing |
| gemini-4-carbon | output | $20.00 | 2000000 | https://aistudio.google.com/docs/pricing |
| gemini-4-carbon | cacheRead | $0.20 | 20000 | https://aistudio.google.com/docs/pricing |
| gemini-4-carbon | reasoning | $20.00 | 2000000 | https://aistudio.google.com/docs/pricing |
| gemini-4-neon | input | $3.00 | 300000 | https://aistudio.google.com/docs/pricing |
| gemini-4-neon | output | $15.00 | 1500000 | https://aistudio.google.com/docs/pricing |
| gemini-4-neon | cacheRead | $0.15 | 15000 | https://aistudio.google.com/docs/pricing |
| gemini-4-neon | reasoning | $15.00 | 1500000 | https://aistudio.google.com/docs/pricing |
| gemini-4-hydrogen | input | $1.50 | 150000 | https://aistudio.google.com/docs/pricing |
| gemini-4-hydrogen | output | $7.50 | 750000 | https://aistudio.google.com/docs/pricing |
| gemini-4-hydrogen | cacheRead | $0.075 | 7500 | https://aistudio.google.com/docs/pricing |
| gemini-4-hydrogen | reasoning | $7.50 | 750000 | https://aistudio.google.com/docs/pricing |

## Checked 2026-12-15

Read on 2026-12-15 from the pages named in each row. Prices are Standard tier, short context; converted to millicents
per 1M tokens ($1.00 = 100000).

### Read from

- OpenAI prices: https://developers.openai.com/api/docs/pricing. Every other OpenAI row in the catalog matches the page.
- gpt-6.3-astra: https://developers.openai.com/api/docs/models/gpt-6.3-astra. "GPT-6.3 Astra", "Latest", "1,050,000
  context window", "128,000 max output tokens", input text, image and audio, features streaming, structured_outputs,
  function_calling, image_input, prompt_caching, Chat Completions supported. Only the model id is listed, so `aliases`
  is empty. Reasoning effort `low` to `max`, no `none`, no default stated, so `reasoningEffort` is null. No mention
  of temperature, so `temperature` is true as for the other OpenAI models. Long context (>272K input): input $16,
  cached $0.80, output $60, 30m write $20; not modelled, as before.
- gpt-5.6-sol: https://developers.openai.com/api/docs/models/gpt-5.6-sol. The promotional price ended (decision 3 of
  the first review); neither page names a promotion for it now.
- Gemini prices: https://aistudio.google.com/docs/pricing; models: https://aistudio.google.com/docs/models. No new
  Gemini 4 chat model; Carbon, Neon and Hydrogen match the catalog.

### Decisions to confirm

1. **Gemini 4 cache writes become billed on 2027-01-12.** The pricing page: "Starting January 12, 2027, cache writes on
   all Gemini 4 models cost 1.25x your service tier's base input rate." The catalog holds one rate per type and no
   start date, so `notBilled: [CACHE_WRITE]` stays until that day; a change on or after 2027-01-12 must set
   `cacheWrite` (Carbon $5.00, Neon $3.75, Hydrogen $1.875 by that multiplier, to be read from the page then).
2. **Left out:** `gemini-3.8-flash` and `gemini-3.6-flash` (prices change on 2027-01-01), the other Gemini 3.x and 2.5
   models, the Gemini Live models, `gpt-5.5-pro`, `gpt-5.4-pro` (no cached-input price) and the older OpenAI models.
3. **gpt-6.2-astra stays ACTIVE.** gpt-6.3-astra is now "Latest", but no page marks 6.2 Astra deprecated.

### Every price

| Model | Field | As quoted | Millicents / 1M | Page |
|---|---|---|---|---|
| gpt-6.3-astra | input | $8.00 | 800000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.3-astra | output | $40.00 | 4000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.3-astra | cacheRead | $0.40 | 40000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.3-astra | cacheWrite | $10.00 | 1000000 | https://developers.openai.com/api/docs/pricing |
| gpt-6.3-astra | reasoning | $40.00 | 4000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | input | $5.00 (was $4.00) | 500000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | output | $30.00 (was $20.00) | 3000000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | cacheRead | $0.50 (was $0.40) | 50000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | cacheWrite | $6.25 (was $5.00) | 625000 | https://developers.openai.com/api/docs/pricing |
| gpt-5.6-sol | reasoning | $30.00 (was $20.00) | 3000000 | https://developers.openai.com/api/docs/pricing |

## Checked 2026-12-30

Read on 2026-12-30 from the pages named in each row. Prices are Standard tier, short context; converted to millicents
per 1M tokens ($1.00 = 100000). Every price already in the catalog still matches its page.

### Read from

- Claude Opus 5.6 and Claude Sonnet 5.6: https://platform.claude.com/docs/en/models/overview. "Latest models", 1M
  context, 128K max output; "All current models support text and image input, text output, multilingual capabilities,
  and tool use". Active, retirement "Not sooner than December 21, 2027"
  (https://platform.claude.com/docs/en/about-claude/model-deprecations). Both are in the `supportedModels` of
  https://platform.claude.com/docs/en/build-with-claude/structured-outputs.
- Their request settings: https://platform.claude.com/docs/en/models/opus-5-6/migration-guide ("Omit `temperature`,
  `top_p`, and `top_k`") and https://platform.claude.com/docs/en/models/sonnet-5-6/migration-guide (the same words), so
  `temperature` is false.
- Their efforts: https://platform.claude.com/docs/en/build-with-claude/effort, each "supports all five effort levels".
- Gemini Helium: https://aistudio.google.com/docs/models/gemini-helium. 1,048,576 "unified input and output token
  limit", max output 65,536 by default, image input, function calling and structured outputs supported, caching
  "Supported (Implicit only)", "Stable". Released 2026-12-18, no shutdown date
  (https://aistudio.google.com/docs/deprecations). "Remove `temperature`, `top_p`, and `top_k` from requests"
  (https://aistudio.google.com/docs/whats-new-gemini-helium), so `temperature` is false.
- OpenAI: https://developers.openai.com/api/docs/pricing, https://developers.openai.com/api/docs/deprecations and
  https://developers.openai.com/api/docs/models. No new chat model, and no catalog model is on the deprecations page.

### Decisions to confirm

1. **`harness.defaultEffort` is `medium` for the two new Claude models.** Measured 2026-12-30 against a local fake API
   with the adapter's flags: Claude Code 2.1.358, which the image now pins, sends `medium` for all six Claude models.
   2.1.345 and 2.1.352 log `claude-code:unrecognized_model` for the two new ones and send `high`, so an install still
   on the 2.1.345 image shows `medium` for them while its CLI sends `high`.
2. **No status changed.** claude-opus-5-5, claude-sonnet-5-5 and gemini-4-hydrogen have a successor, but their vendors
   list them as active. gpt-6-sol stays DEPRECATED (the operator's decision; OpenAI's page does not list it).
3. **Claude Opus 5.6 requires 30-day data retention** unless the organization is eligible for zero data retention with
   it; otherwise the API answers 400. The catalog has no field for this.
4. **Gemini Helium's cache writes** follow the other Gemini 4 models: listed under Gemini 4 on the models page, free
   today, 1.25x input from 2027-01-12. So `notBilled: [CACHE_WRITE]` until then.
5. **Left out:** `claude-mythos-5-2` (limited availability), the Gemini Live and Decision models (not chat models), and
   the models left out before.

### Every price

| Model | Field | As quoted | Millicents / 1M | Page |
|---|---|---|---|---|
| claude-opus-5-6 | input | $4 | 400000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-6 | output | $20 | 2000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-6 | cacheRead | $0.20 | 20000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-6 | cacheWrite | $5 | 500000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-6 | cacheWrite1h | $8 | 800000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-opus-5-6 | reasoning | $20 | 2000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | input | $2 | 200000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | output | $10 | 1000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | cacheRead | $0.10 | 10000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | cacheWrite | $2.50 | 250000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | cacheWrite1h | $4 | 400000 | https://platform.claude.com/docs/en/about-claude/pricing |
| claude-sonnet-5-6 | reasoning | $10 | 1000000 | https://platform.claude.com/docs/en/about-claude/pricing |
| gemini-helium | input | $1.50 | 150000 | https://aistudio.google.com/docs/pricing |
| gemini-helium | output | $7.50 | 750000 | https://aistudio.google.com/docs/pricing |
| gemini-helium | cacheRead | $0.075 | 7500 | https://aistudio.google.com/docs/pricing |
| gemini-helium | reasoning | $7.50 | 750000 | https://aistudio.google.com/docs/pricing |
