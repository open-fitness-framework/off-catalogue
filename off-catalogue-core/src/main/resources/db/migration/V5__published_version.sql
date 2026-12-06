-- PROJ-6: versions of published profiles and assertion definitions.
-- Never change this file after merge: corrections are a new migration.

-- One row per stored profile or definition document. An id + version names exactly one digest
-- (unique key); a digest is one document with one id and one version (primary key). name, kind
-- (definitions) and purpose_id (profiles) are copies of the document's members for the metadata
-- and the versions list. Rows are never updated.
CREATE TABLE published_version (
  digest       text COLLATE "C" PRIMARY KEY,
  id           text COLLATE "C" NOT NULL CHECK (char_length(id) BETWEEN 1 AND 2048),
  version      text COLLATE "C" NOT NULL CHECK (char_length(version) BETWEEN 1 AND 255),
  artifact_type text NOT NULL CHECK (artifact_type IN ('profile', 'definition')),
  name         text NOT NULL,
  kind         text CHECK (kind IN ('test', 'measurement')),
  purpose_id   text COLLATE "C",
  CHECK ((artifact_type = 'definition') = (kind IS NOT NULL)),
  CHECK ((artifact_type = 'profile') = (purpose_id IS NOT NULL)),
  UNIQUE (id, version),
  FOREIGN KEY (id, digest) REFERENCES artifact_id (id, digest) ON DELETE RESTRICT
);
