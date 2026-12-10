-- Round-aware re-review, slice 1 (docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md).
--
-- major_blocks_from_round: "Only Major and above block from round". From this round of a pull request's review only
-- open findings at Major and above block approval, and a new finding off the changed lines is posted only when it is a
-- Blocker. 0 is Never. Every repository, existing ones included, starts at 3 (the operator's decision, 2026-12-10).
--
-- The work-item change triggers (V104) compare the whole repository row, so this column needs no trigger of its own.
ALTER TABLE repository ADD COLUMN major_blocks_from_round INT NOT NULL DEFAULT 3
    CONSTRAINT repository_major_blocks_from_round_known
        CHECK (major_blocks_from_round = 0 OR major_blocks_from_round BETWEEN 2 AND 6);
