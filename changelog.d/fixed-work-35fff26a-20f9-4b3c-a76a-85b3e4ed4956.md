---
headline: Idle work items no longer delay tracker comment checks
---
- The factory skips ineligible items with no outstanding work before filling each
  polling batch. Items with pending approvals, ongoing work or open pull requests
  still receive checks on supported trackers.
