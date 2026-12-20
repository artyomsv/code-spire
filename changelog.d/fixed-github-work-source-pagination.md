---
headline: GitHub scans can recover missed labels beyond the first 100 open issues and pull requests
---
- Scans now continue when GitHub links to the next page by repository ID, even if the current
  page contains only pull requests.
- When a scan reports `scan_unavailable`, look for the source UUID in the orchestrator logs.
  One warning identifies the failed scan step and includes a safe reason or an evidence failure code.
