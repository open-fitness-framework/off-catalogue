-- PROJ-9: issuer directory. Maintained in the ingest transaction of every new report row (PROJ-7)
-- and filled here from the reports stored before. Never change this file after merge: corrections
-- are a new migration.
--
-- issuer is the key: the directory is sorted and filtered by it. An issuer is printable ASCII
-- (off-core's URI rule) and at most 2048 characters (refused before anything is stored, PROJ-7),
-- so it fits into an index entry. Times are the storage times of the report rows.
CREATE TABLE issuer_entry (
  issuer           text COLLATE "C" PRIMARY KEY CHECK (char_length(issuer) BETWEEN 1 AND 2048),
  first_report_at  timestamptz NOT NULL,
  last_report_at   timestamptz NOT NULL,
  report_count     bigint NOT NULL CHECK (report_count >= 1),
  CHECK (first_report_at <= last_report_at)
);

-- The keys an issuer used. kid_key is the SHA-256 (hex) of the kid: a kid has no length limit of
-- its own, so only the fixed-length key goes into the primary key.
CREATE TABLE issuer_kid (
  issuer           text COLLATE "C" NOT NULL REFERENCES issuer_entry (issuer) ON DELETE RESTRICT,
  kid_key          text COLLATE "C" NOT NULL CHECK (kid_key ~ '^[0-9a-f]{64}$'),
  kid              text COLLATE "C" NOT NULL CHECK (char_length(kid) >= 1),
  first_report_at  timestamptz NOT NULL,
  last_report_at   timestamptz NOT NULL,
  PRIMARY KEY (issuer, kid_key),
  CHECK (first_report_at <= last_report_at)
);

-- The most recently used keys of an issuer
CREATE INDEX issuer_kid_recent ON issuer_kid (issuer, last_report_at DESC);

-- Reports stored before this feature
INSERT INTO issuer_entry (issuer, first_report_at, last_report_at, report_count)
SELECT issuer, min(ingested_at), max(ingested_at), count(DISTINCT id)
FROM report
GROUP BY issuer;

INSERT INTO issuer_kid (issuer, kid_key, kid, first_report_at, last_report_at)
SELECT issuer, encode(sha256(convert_to(kid, 'UTF8')), 'hex'), kid, min(ingested_at),
       max(ingested_at)
FROM report
GROUP BY issuer, kid;
