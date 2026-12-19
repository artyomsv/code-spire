- A gate's or a publisher pod's log (new in this release) is read up to 16 MiB, and one that reaches the bound is
  refused: a cut log could have parked a long build on an earlier commit than its gate accepted. The orphan watchdog
  reports such a run and reclaims its unit.
