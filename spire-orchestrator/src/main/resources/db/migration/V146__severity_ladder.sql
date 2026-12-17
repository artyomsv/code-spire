-- The severity ladder (docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md): what a new
-- finding must be to be posted, and to hold the pull request, gets stricter by round.
--
-- blockers_from_round: "Only Blockers block from round". From this round a new finding is posted only when it is a
-- Blocker; an open Major from an earlier round still blocks. 0 is never. It replaces the app-wide round limit.
ALTER TABLE repository ADD COLUMN blockers_from_round INT NOT NULL DEFAULT 4
    CONSTRAINT repository_blockers_from_round_known
        CHECK (blockers_from_round = 0 OR blockers_from_round BETWEEN 2 AND 20);

-- documents_may_block: whether a finding in a document may hold the pull request. Off: only a security Blocker does.
ALTER TABLE repository ADD COLUMN documents_may_block BOOLEAN NOT NULL DEFAULT FALSE;

-- "Never" for the whole deployment stays never; any other stored limit becomes the new default.
UPDATE repository SET blockers_from_round = 0
 WHERE EXISTS (SELECT 1 FROM app_setting WHERE key = 'review.round-limit' AND btrim(value) = '0');
DELETE FROM app_setting WHERE key = 'review.round-limit';

-- Major and above from round 2, not 3. A stored 3 cannot be told from the old default, so it moves too (release note).
UPDATE repository SET major_blocks_from_round = 2 WHERE major_blocks_from_round = 3;
ALTER TABLE repository ALTER COLUMN major_blocks_from_round SET DEFAULT 2;
