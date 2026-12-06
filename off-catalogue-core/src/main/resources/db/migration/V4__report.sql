-- PROJ-7: report ingest. One row per stored report digest, written in the same transaction as the
-- artifact, id and provenance rows. Never change this file after merge: corrections are a new
-- migration.
--
-- series is the SHA-256 (hex) of issuer, a NUL character and id: one fixed-length key per issuer
-- + id, so that the index never depends on the length of an issuer. payload_jcs is the SHA-256
-- (hex) of the JWS payload after JCS (RFC 8785). Two reports of one series with different
-- payload_jcs are an equivocation (OFF 10.2); it is computed when read, never stored.
CREATE TABLE report (
  digest       text COLLATE "C" PRIMARY KEY REFERENCES artifact (digest) ON DELETE RESTRICT,
  id           text COLLATE "C" NOT NULL CHECK (char_length(id) BETWEEN 1 AND 2048),
  issuer       text COLLATE "C" NOT NULL CHECK (char_length(issuer) >= 1),
  kid          text COLLATE "C" NOT NULL CHECK (char_length(kid) >= 1),
  series       text COLLATE "C" NOT NULL CHECK (series ~ '^[0-9a-f]{64}$'),
  payload_jcs  text COLLATE "C" NOT NULL CHECK (payload_jcs ~ '^[0-9a-f]{64}$'),
  ingested_at  timestamptz NOT NULL,
  FOREIGN KEY (id, digest) REFERENCES artifact_id (id, digest) ON DELETE RESTRICT
);

-- The variants of one issuer + id (equivocation check, report.equivocation log)
CREATE INDEX report_variants ON report (series, payload_jcs, digest);
