-- PROJ-4: write-once, content-addressed artifact store.
-- One row per digest; the bytes of report, profile and definition live here (at most 1 MiB),
-- the other six types in the blob store under sha256/<hex>. Rows are never updated.
CREATE TABLE artifact (
  digest        text COLLATE "C" PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
  artifact_type text NOT NULL CHECK (artifact_type IN (
                  'report', 'profile', 'definition', 'method', 'schema', 'schema-bundle',
                  'codelist', 'configuration', 'evidence')),
  media_type    text NOT NULL CHECK (char_length(media_type) BETWEEN 3 AND 255),
  size          bigint NOT NULL CHECK (size >= 0),
  stored_at     timestamptz NOT NULL,
  location      text NOT NULL CHECK (location IN ('database', 'blob')),
  content       bytea,
  CHECK ((location = 'database') = (artifact_type IN ('report', 'profile', 'definition'))),
  CHECK ((location = 'database') = (content IS NOT NULL)),
  CHECK (content IS NULL OR (octet_length(content) = size AND size <= 1048576))
);

-- The ids a digest is held under (evidence has none). stored_at is a copy of artifact.stored_at,
-- so that the versions of an id are paged in order from one index.
CREATE TABLE artifact_id (
  id         text COLLATE "C" NOT NULL CHECK (char_length(id) BETWEEN 1 AND 2048),
  digest     text COLLATE "C" NOT NULL REFERENCES artifact (digest) ON DELETE RESTRICT,
  stored_at  timestamptz NOT NULL,
  PRIMARY KEY (id, digest)
);

-- Versions of an id, oldest first, keyset pagination
CREATE INDEX artifact_id_versions ON artifact_id (id, stored_at, digest);
-- Sorted ids of a digest (metadata)
CREATE INDEX artifact_id_by_digest ON artifact_id (digest, id);
