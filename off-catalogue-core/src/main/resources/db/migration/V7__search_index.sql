-- PROJ-8: search indexes of reports and profiles. Written in the ingest transaction of every new
-- report row (PROJ-7) and the publication transaction of every new profile (PROJ-6). Reports and
-- profiles stored before are indexed by `ofc migrate` right after this migration (IndexBackfill):
-- the parameters are compared by off-core's JCS, which SQL cannot reproduce. Never change this
-- file after merge: corrections are a new migration.
--
-- Every *_key column is the SHA-256 (hex) of a value of any length, so that no id or URI can break
-- an index entry; the value itself is kept next to it for the answer. Every search index ends in
-- (stored_at DESC, digest): newest stored first, then by digest, read in keyset pages.

-- One row per stored report digest
CREATE TABLE report_entry (
  digest                   text COLLATE "C" PRIMARY KEY REFERENCES report (digest) ON DELETE RESTRICT,
  stored_at                timestamptz NOT NULL,
  issuer                   text COLLATE "C" NOT NULL CHECK (char_length(issuer) BETWEEN 1 AND 2048),
  asset_id                 text NOT NULL,
  asset_key                text COLLATE "C" NOT NULL CHECK (asset_key ~ '^[0-9a-f]{64}$'),
  representation_id        text NOT NULL,
  representation_key       text COLLATE "C" NOT NULL CHECK (representation_key ~ '^[0-9a-f]{64}$'),
  snapshot_id              text NOT NULL,
  snapshot_key             text COLLATE "C" NOT NULL CHECK (snapshot_key ~ '^[0-9a-f]{64}$'),
  digest_kind              text NOT NULL CHECK (digest_kind IN ('content', 'manifest')),
  subject_digest_algorithm text NOT NULL,
  subject_digest           text COLLATE "C" NOT NULL CHECK (char_length(subject_digest) BETWEEN 1 AND 1024),
  issued_at                timestamptz NOT NULL,
  valid_from               timestamptz NOT NULL,
  valid_until              timestamptz,
  assessment_ended_at      timestamptz NOT NULL,
  statement_count          integer NOT NULL CHECK (statement_count >= 0)
);

CREATE INDEX report_entry_recent ON report_entry (stored_at DESC, digest);
CREATE INDEX report_entry_asset ON report_entry (asset_key, stored_at DESC, digest);
CREATE INDEX report_entry_representation ON report_entry (representation_key, stored_at DESC, digest);
CREATE INDEX report_entry_snapshot ON report_entry (snapshot_key, stored_at DESC, digest);
CREATE INDEX report_entry_subject_digest ON report_entry (subject_digest, stored_at DESC, digest);
CREATE INDEX report_entry_issuer ON report_entry (issuer, stored_at DESC, digest);

-- One row per report and distinct statement (definition ArtifactRef + JCS of the parameters).
-- position is the index of the first record with this statement.
CREATE TABLE report_statement (
  digest               text COLLATE "C" NOT NULL REFERENCES report_entry (digest) ON DELETE RESTRICT,
  statement_key        text COLLATE "C" NOT NULL CHECK (statement_key ~ '^[0-9a-f]{64}$'),
  ref_key              text COLLATE "C" NOT NULL CHECK (ref_key ~ '^[0-9a-f]{64}$'),
  definition_key       text COLLATE "C" NOT NULL CHECK (definition_key ~ '^[0-9a-f]{64}$'),
  parameters_key       text COLLATE "C" NOT NULL CHECK (parameters_key ~ '^[0-9a-f]{64}$'),
  stored_at            timestamptz NOT NULL,
  position             integer NOT NULL CHECK (position >= 0),
  definition_id        text NOT NULL,
  definition_algorithm text NOT NULL,
  definition_digest    text NOT NULL,
  parameters           text NOT NULL,
  PRIMARY KEY (digest, statement_key)
);

CREATE INDEX report_statement_statement ON report_statement (statement_key, stored_at DESC, digest);
CREATE INDEX report_statement_ref ON report_statement (ref_key, stored_at DESC, digest);
CREATE INDEX report_statement_definition ON report_statement (definition_key, stored_at DESC, digest)
  INCLUDE (parameters_key);

-- One row per stored profile digest
CREATE TABLE profile_entry (
  digest       text COLLATE "C" PRIMARY KEY REFERENCES published_version (digest) ON DELETE RESTRICT,
  stored_at    timestamptz NOT NULL,
  id           text COLLATE "C" NOT NULL,
  version      text COLLATE "C" NOT NULL,
  name         text NOT NULL,
  purpose_id   text NOT NULL,
  purpose_key  text COLLATE "C" NOT NULL CHECK (purpose_key ~ '^[0-9a-f]{64}$')
);

CREATE INDEX profile_entry_recent ON profile_entry (stored_at DESC, digest);
CREATE INDEX profile_entry_purpose ON profile_entry (purpose_key, stored_at DESC, digest);

-- The requirements of a profile in document order, with their statement keys
CREATE TABLE profile_requirement (
  digest          text COLLATE "C" NOT NULL REFERENCES profile_entry (digest) ON DELETE RESTRICT,
  position        integer NOT NULL CHECK (position >= 0),
  requirement_id  text NOT NULL,
  statement_key   text COLLATE "C" NOT NULL CHECK (statement_key ~ '^[0-9a-f]{64}$'),
  PRIMARY KEY (digest, position)
);

-- The distinct definitions (ArtifactRefs) a profile's requirements pin; position is the index of
-- the first requirement pinning it
CREATE TABLE profile_definition (
  digest               text COLLATE "C" NOT NULL REFERENCES profile_entry (digest) ON DELETE RESTRICT,
  ref_key              text COLLATE "C" NOT NULL CHECK (ref_key ~ '^[0-9a-f]{64}$'),
  definition_key       text COLLATE "C" NOT NULL CHECK (definition_key ~ '^[0-9a-f]{64}$'),
  stored_at            timestamptz NOT NULL,
  position             integer NOT NULL CHECK (position >= 0),
  definition_id        text NOT NULL,
  definition_algorithm text NOT NULL,
  definition_digest    text NOT NULL,
  PRIMARY KEY (digest, ref_key)
);

CREATE INDEX profile_definition_definition ON profile_definition (definition_key, stored_at DESC, digest);
CREATE INDEX profile_definition_ref ON profile_definition (ref_key, stored_at DESC, digest);
