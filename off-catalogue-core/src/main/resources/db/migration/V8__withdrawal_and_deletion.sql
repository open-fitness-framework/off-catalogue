-- PROJ-12: withdrawal and legal deletion. Never change this file after merge: corrections are a new
-- migration. Expand only: the previous image keeps working against this schema (it never reads the
-- new columns and tables).

-- One row per withdrawn digest. Reinstating deletes the row; withdrawing again keeps the first time.
CREATE TABLE artifact_withdrawal (
  digest        text COLLATE "C" PRIMARY KEY REFERENCES artifact (digest) ON DELETE RESTRICT,
  withdrawn_at  timestamptz NOT NULL
);

-- A copy of the withdrawal time on the search rows, written in the same transaction as the
-- withdrawal record, so that a search hides withdrawn items with a condition on the rows it already
-- reads in index order. NULL: not withdrawn. Adding a nullable column rewrites no table.
ALTER TABLE report_entry ADD COLUMN withdrawn_at timestamptz;
ALTER TABLE report_statement ADD COLUMN withdrawn_at timestamptz;
ALTER TABLE profile_entry ADD COLUMN withdrawn_at timestamptz;
ALTER TABLE profile_definition ADD COLUMN withdrawn_at timestamptz;

-- One row per legally deleted digest: all that remains of it. No foreign key: the artifact row is
-- gone. The type is kept for the answer and the log; never an id, a publisher or a note.
CREATE TABLE artifact_tombstone (
  digest         text COLLATE "C" PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
  artifact_type  text NOT NULL CHECK (artifact_type IN (
                   'report', 'profile', 'definition', 'method', 'schema', 'schema-bundle',
                   'codelist', 'configuration', 'evidence')),
  deleted_at     timestamptz NOT NULL,
  reason         text NOT NULL CHECK (reason IN (
                   'personal-data', 'copyright', 'illegal-content', 'court-order', 'other'))
);

-- The issuer directory after a deletion (PROJ-9 entry recalculated): first and last report time of
-- an issuer, and of one of its keys. A kid has no length limit, so its md5 is the key part.
CREATE INDEX report_issuer_time ON report (issuer, ingested_at);
CREATE INDEX report_issuer_kid_time ON report (issuer, md5(kid), ingested_at);
