-- PROJ-15: GET /v1/definitions lists the published definitions in id order (byte order), then by
-- storage time and digest, optionally by kind, withdrawn ones left out unless included. Never
-- change this file after merge: corrections are a new migration. Expand only: the previous image
-- never reads the new column (a definition it withdraws keeps no mark here until it is withdrawn
-- again; withdrawals are rare and the old image runs only during a rollout).

-- A copy of the withdrawal time on the published version of a definition, written in the same
-- transaction as the withdrawal record (as on the search rows of V8). NULL: not withdrawn.
ALTER TABLE published_version ADD COLUMN withdrawn_at timestamptz;

UPDATE published_version v SET withdrawn_at = w.withdrawn_at
FROM artifact_withdrawal w
WHERE w.digest = v.digest AND v.artifact_type = 'definition';

-- Definitions in id order; the storage time comes from the primary key of artifact_id
CREATE INDEX published_version_definition ON published_version (id, digest)
  WHERE artifact_type = 'definition';

-- Definitions of one kind in id order
CREATE INDEX published_version_definition_kind ON published_version (kind, id, digest)
  WHERE artifact_type = 'definition';
