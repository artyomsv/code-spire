---
headline: Ineligible tickets now appear separately from All on the Work items page
refs: artyomsv/code-spire#642
---
- All shows and counts only tickets outside the Not eligible group, leaving more room on each page.
- Choose Not eligible to inspect excluded tickets. Both counts stay visible when you switch filters.
- `GET /api/work-items` without `status` now leaves out the tickets that are not eligible. Ask for `status=not_eligible` to get them.
