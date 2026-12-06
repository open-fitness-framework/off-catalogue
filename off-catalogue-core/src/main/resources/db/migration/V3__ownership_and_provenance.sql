-- PROJ-5: id ownership, type lock and publisher provenance.
-- Never change this file after merge: corrections are a new migration.

-- One row per id the catalogue holds. artifact_type is fixed by the first publication under the id
-- (every digest under one id has the same type). owner_sub is the gateway sub of the first
-- publisher; NULL for report ids (no owner by design) and for ids held before this feature (only an
-- operator assigns them, `ofc ownership reassign --id`).
CREATE TABLE held_id (
  id            text COLLATE "C" PRIMARY KEY CHECK (char_length(id) BETWEEN 1 AND 2048),
  artifact_type text NOT NULL CHECK (artifact_type IN (
                  'report', 'profile', 'definition', 'method', 'schema', 'schema-bundle',
                  'codelist', 'configuration')),
  owner_sub     text COLLATE "C" CHECK (char_length(owner_sub) BETWEEN 1 AND 255),
  created_at    timestamptz NOT NULL,
  CHECK (artifact_type <> 'report' OR owner_sub IS NULL)
);

-- Ids owned by a sub (reassign --from, pseudonymise)
CREATE INDEX held_id_by_owner ON held_id (owner_sub, id) WHERE owner_sub IS NOT NULL;

-- Ids that exist already: type from their first digest, no owner
INSERT INTO held_id (id, artifact_type, owner_sub, created_at)
SELECT DISTINCT ON (i.id) i.id, a.artifact_type, NULL, i.stored_at
FROM artifact_id i JOIN artifact a ON a.digest = i.digest
ORDER BY i.id, i.stored_at, i.digest;

-- Who first stored a digest (from this feature on). The label is the public label of the gateway
-- account at that time; the sub is private and never served.
CREATE TABLE artifact_provenance (
  digest          text COLLATE "C" PRIMARY KEY REFERENCES artifact (digest) ON DELETE RESTRICT,
  publisher_sub   text COLLATE "C" NOT NULL CHECK (char_length(publisher_sub) BETWEEN 1 AND 255),
  publisher_label text CHECK (char_length(publisher_label) BETWEEN 1 AND 128),
  recorded_at     timestamptz NOT NULL
);

CREATE INDEX artifact_provenance_by_sub ON artifact_provenance (publisher_sub);

-- Who added an id + digest pair (from this feature on).
CREATE TABLE artifact_id_provenance (
  id              text COLLATE "C" NOT NULL,
  digest          text COLLATE "C" NOT NULL,
  publisher_sub   text COLLATE "C" NOT NULL CHECK (char_length(publisher_sub) BETWEEN 1 AND 255),
  publisher_label text CHECK (char_length(publisher_label) BETWEEN 1 AND 128),
  recorded_at     timestamptz NOT NULL,
  PRIMARY KEY (id, digest),
  FOREIGN KEY (id, digest) REFERENCES artifact_id (id, digest) ON DELETE RESTRICT
);

CREATE INDEX artifact_id_provenance_by_sub ON artifact_id_provenance (publisher_sub);
