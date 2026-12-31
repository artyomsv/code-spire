---
headline: A job log that stops half way is read a second time
refs: artyomsv/code-spire#747
---
- When the text of a job log takes more than five seconds after GitHub started to answer, the app asks once more, if there is time.
  Before, a repair could wait for a person because of it. A very large log on a slow connection can fail both times.
