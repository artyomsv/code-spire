---
headline: A failed run says what went wrong in plain words, with the vendor's message
refs: artyomsv/code-spire#626
---
- The Failure section of a run page now has a readable title with the code as a small label, the vendor's error in its own
  words, without the secrets that the app recognises. A complete https address in it is a link when it passes a safety check. The session and request ids can be copied for a support ticket.
- One line says whether anything was pushed and what was charged, or that it is not known.
- When the error code shows that the credential or the vendor's account is the cause, the section links to Settings → AI providers.
- The review page shows the same section when its review ran on a harness and that run failed. Failure texts of such
  reviews and replies use the same titles.
- Runs that failed before the update keep their old text under the new title.
- Upgrading: update the orchestrator before the dashboard, and the run worker together with its publisher image. See docs/HISTORY.md, "Upgrading from v0.5.0".
