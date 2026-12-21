---
headline: Idle work items no longer delay tracker comment checks
---
- The factory skips ineligible items with no outstanding work before filling each
  polling batch. Items with pending approvals, ongoing work or open pull requests
  still receive checks on supported trackers.
- GitHub scans skip individual issue and timeline checks for known idle items when
  the issue list rules out all mapped labels and the stored decision still applies.
  Scans still read each list page and verify new issues, possible matches and
  uncertain labels. A later scan can pick up a qualifying label if delivery fails.
- Comments posted while an item was idle no longer interrupt a later approval.
