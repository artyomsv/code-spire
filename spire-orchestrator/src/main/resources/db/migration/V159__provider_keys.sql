-- One key table for reviews and runs (docs/superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md).
--
-- harness_credential becomes the one table of vendor keys, and each API key belongs to one llm_provider, which holds
-- the base URL. llm_provider.api_key is emptied by the orchestrator at startup, because moving a secret means
-- decrypting it. A seat (auth_mode SUBSCRIPTION) has no provider and does not change.
--
-- Take a backup and stop every orchestrator before upgrading: an older one adds keys with no provider, which the
-- CHECK below refuses. There is no rollback without the backup.

-- ON DELETE SET NULL lets a provider go while an erased key still names what paid for a run. For a live key the
-- CHECK below turns the same delete into a refusal: its secret would be left with no endpoint.
ALTER TABLE harness_credential
    ADD COLUMN provider_id       UUID REFERENCES llm_provider (id) ON DELETE SET NULL,
    ADD COLUMN budget_millicents BIGINT CHECK (budget_millicents > 0),
    ADD COLUMN budget_reset_day  INT NOT NULL DEFAULT 1 CHECK (budget_reset_day BETWEEN 1 AND 31),
    -- When the secret last changed under the same id, so an older charge can be told from a newer one.
    ADD COLUMN key_changed_at    TIMESTAMPTZ,
    -- Which secret the row holds. A run keeps the version it was given: a dispatch reads the key a moment before it
    -- writes its run, so the time a run started cannot tell which secret it carries.
    ADD COLUMN secret_version    INT NOT NULL DEFAULT 1;

-- Counted here, so no writer of a secret can forget it: an operator's change, a new sign-in, a renewed seat.
CREATE FUNCTION harness_credential_next_secret() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.secret_version := OLD.secret_version + 1;
    RETURN NEW;
END
$$;
CREATE TRIGGER harness_credential_secret_changed BEFORE UPDATE OF api_key ON harness_credential
    FOR EACH ROW WHEN (OLD.api_key IS DISTINCT FROM NEW.api_key) EXECUTE FUNCTION harness_credential_next_secret();

-- The version of the secret the run was given. NULL for a run from before this, and for one that names no key.
ALTER TABLE factory_run ADD COLUMN credential_version INT;

ALTER TABLE llm_provider ALTER COLUMN api_key DROP NOT NULL;

-- The address the provider's own key was in use at. A key that cannot be decrypted stays in api_key, and a later start
-- can move it, as after a restored keyset. The provider may have another address by then, and the key must not follow it.
ALTER TABLE llm_provider ADD COLUMN api_key_base_url TEXT;
UPDATE llm_provider SET api_key_base_url = base_url WHERE api_key IS NOT NULL;

-- The form in which two base URLs are compared, and in which a provider made for a key is stored. A trailing slash
-- says nothing. A vendor's own host with no path means that vendor's API: the harness key screen suggested the host
-- alone for some vendors where the LLM screen suggested the versioned path, and a harness never read the value. Kept
-- after this migration because the pool finds or makes the provider of a new key by the same rule.
CREATE FUNCTION provider_base_url(vendor TEXT, url TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE
               WHEN vendor = 'openai' AND given IN ('', 'https://api.openai.com')
                   THEN 'https://api.openai.com/v1'
               WHEN vendor = 'anthropic' AND given IN ('', 'https://api.anthropic.com')
                   THEN 'https://api.anthropic.com/v1'
               WHEN vendor = 'gemini' AND given IN ('', 'https://generativelanguage.googleapis.com')
                   THEN 'https://generativelanguage.googleapis.com/v1beta'
               ELSE given
           END
      FROM (SELECT rtrim(btrim(coalesce(url, '')), '/') AS given) cleaned
$$;

-- Each live key goes to the switched-on provider of its vendor and URL: the default first, then the oldest. A
-- switched-off provider is not a match, because joining it would switch the key off too.
UPDATE harness_credential k
   SET provider_id = (SELECT p.id FROM llm_provider p
                       WHERE p.enabled AND p.type = k.type
                         AND provider_base_url(p.type, p.base_url) = provider_base_url(k.type, k.base_url)
                       ORDER BY p.is_default DESC, p.created_at, p.id
                       LIMIT 1)
 WHERE k.auth_mode = 'API_KEY' AND k.erased_at IS NULL;

-- One provider for each vendor and URL that had none, named after its first key. Not the default, so no review moves
-- to it. llm_provider.name is not unique, so a label equal to another provider's name is no conflict.
INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)
SELECT DISTINCT ON (k.type, provider_base_url(k.type, k.base_url))
       gen_random_uuid(), k.label, k.type, provider_base_url(k.type, k.base_url), TRUE, FALSE
  FROM harness_credential k
 WHERE k.auth_mode = 'API_KEY' AND k.erased_at IS NULL AND k.provider_id IS NULL
 ORDER BY k.type, provider_base_url(k.type, k.base_url), k.created_at, k.id;

-- The keys left over: exactly one switched-on provider matches each now, the one just made.
UPDATE harness_credential k
   SET provider_id = p.id
  FROM llm_provider p
 WHERE k.auth_mode = 'API_KEY' AND k.erased_at IS NULL AND k.provider_id IS NULL
   AND p.enabled AND p.type = k.type
   AND provider_base_url(p.type, p.base_url) = provider_base_url(k.type, k.base_url);

-- From here base_url of an API key is the address the key was accepted at, and nothing else: its secret is sent to an
-- address only while the provider still has that one (UsableKeys.AT_ACCEPTED_ADDRESS). A key from before this was in use
-- at the address of the provider it joined. A seat has no provider and keeps its value.
UPDATE harness_credential k
   SET base_url = p.base_url
  FROM llm_provider p
 WHERE p.id = k.provider_id AND k.auth_mode = 'API_KEY' AND k.erased_at IS NULL;

ALTER TABLE harness_credential ADD CONSTRAINT harness_credential_key_has_provider
    CHECK (auth_mode = 'SUBSCRIPTION' OR erased_at IS NOT NULL OR provider_id IS NOT NULL);

-- The key a review round or a reply uses now, so every call of it is sent with the same one; slot is CallRefs' review
-- or follow-up slot. It does not say who paid: each answer names the key its call was sent with, and this row is the
-- fallback for an older worker. A separate agent's call also keeps the key it was sent with, under a slot of its own
-- (AgentCallSlots): when the call fails, that key is checked, and the round may use another one by then.
-- The app never deletes a key named here, it only erases the secret, so the cascade is for a row removed by hand.
CREATE TABLE review_key_use (
    review_id     TEXT        NOT NULL,
    slot          TEXT        NOT NULL,
    credential_id UUID        NOT NULL REFERENCES harness_credential (id) ON DELETE CASCADE,
    chosen_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (review_id, slot)
);
-- Asked before a key is deleted.
CREATE INDEX review_key_use_credential_idx ON review_key_use (credential_id);

-- What a key spent since its last reset is read each time a key is chosen. The cost is in the index, so that sum needs
-- no read of the table.
CREATE INDEX llm_charge_credential_idx ON llm_charge (credential_ref, priced_at) INCLUDE (cost_millicents)
    WHERE credential_ref IS NOT NULL;

-- A key's budget period: midnight UTC of the reset day, or of the month's last day when the month is shorter. The
-- instant goes to UTC wall time and back explicitly, so the session's time zone changes nothing and the functions are
-- IMMUTABLE. The start is inclusive (reset <= at) and the next is exclusive, so an instant is in one period only.
CREATE FUNCTION key_budget_start(reset_day INT, at TIMESTAMPTZ) RETURNS TIMESTAMPTZ LANGUAGE sql IMMUTABLE AS $$
    SELECT max(reset) FROM (
        SELECT (m + (least(reset_day, extract(day FROM m + interval '1 month' - interval '1 day')::int) - 1)
                    * interval '1 day') AT TIME ZONE 'UTC' AS reset
          FROM (VALUES (date_trunc('month', at AT TIME ZONE 'UTC')),
                       (date_trunc('month', at AT TIME ZONE 'UTC') - interval '1 month')) months(m)) resets
     WHERE reset <= at
$$;

CREATE FUNCTION key_budget_next(reset_day INT, at TIMESTAMPTZ) RETURNS TIMESTAMPTZ LANGUAGE sql IMMUTABLE AS $$
    SELECT min(reset) FROM (
        SELECT (m + (least(reset_day, extract(day FROM m + interval '1 month' - interval '1 day')::int) - 1)
                    * interval '1 day') AT TIME ZONE 'UTC' AS reset
          FROM (VALUES (date_trunc('month', at AT TIME ZONE 'UTC')),
                       (date_trunc('month', at AT TIME ZONE 'UTC') + interval '1 month')) months(m)) resets
     WHERE reset > at
$$;
