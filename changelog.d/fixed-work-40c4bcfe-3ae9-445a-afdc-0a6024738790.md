---
headline: A failed image refresh keeps the last verified models and thinking levels
---
- Reviews, replies, builds, drafts and `/fix` keep using the pinned image while its configured
  reference stays the same. A run still fails if the worker cannot obtain that image.
- An unavailable image gets up to three extra refresh attempts, starting after one minute
  and spaced at least a minute apart. Regular refresh continues after those attempts.
  Turning catalogue refresh off also disables retries.
- The build options API reports when each harness or toolchain image was last read and
  when its latest refresh failed.
- The model picker warns when an image read fails and shows when the last good list was
  read, if available. You can still select retained models and thinking levels. The warning
  disappears when the picker receives updated options after recovery. Previously refused
  runs do not restart automatically.
