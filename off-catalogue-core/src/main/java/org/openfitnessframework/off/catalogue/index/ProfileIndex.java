package org.openfitnessframework.off.catalogue.index;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.openfitnessframework.off.catalogue.store.Sha256;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.Requirement;

/**
 * Writes the search index of one profile (PROJ-8 AC-2): its {@code purpose.id}, the statements of
 * its requirements in order and the distinct definitions they pin. Runs inside the transaction that
 * stores the profile (PROJ-6), or in the backfill of {@code ofc migrate}; writes nothing if the
 * digest is indexed.
 */
public final class ProfileIndex {

  private ProfileIndex() {}

  /**
   * Indexes a stored profile. Its storage time is the artifact's.
   *
   * @param handle the transaction that stored the profile (its artifact and version rows)
   * @param digest the profile digest
   * @param profile the profile off-core read from the stored bytes
   * @return true if rows were written, false if the digest was indexed already
   */
  public static boolean index(Handle handle, Sha256 digest, FitnessProfile profile) {
    Objects.requireNonNull(profile, "profile");
    OffsetDateTime at =
        handle
            .createQuery(IndexQueries.STORED_AT)
            .bind(0, digest.hex())
            .mapTo(OffsetDateTime.class)
            .one();
    List<Requirement> requirements = profile.requirements();
    List<IndexedStatement> statements =
        requirements.stream()
            .map(r ->
                IndexedStatement.of(r.statement().definition(), r.statement().parameters())
                    .orElseThrow(() ->
                        // off-core checked the profile; its parameters are JCS-writable
                        new IllegalStateException(
                            "A requirement's parameters cannot be canonicalised.")))
            .toList();
    int inserted =
        handle
            .createUpdate(IndexQueries.INSERT_PROFILE_ENTRY)
            .bind(0, digest.hex())
            .bind(1, at)
            .bind(2, profile.id())
            .bind(3, profile.version())
            .bind(4, profile.name())
            .bind(5, profile.purpose().id())
            .bind(6, IndexedStatement.key(profile.purpose().id()))
            .execute();
    if (inserted == 0) {
      return false;
    }
    if (statements.isEmpty()) {
      return true;
    }
    PreparedBatch batch = handle.prepareBatch(IndexQueries.INSERT_PROFILE_REQUIREMENT);
    Map<String, Integer> refs = new LinkedHashMap<>();
    for (int i = 0; i < statements.size(); i++) {
      IndexedStatement s = statements.get(i);
      batch
          .bind(0, digest.hex())
          .bind(1, i)
          .bind(2, requirements.get(i).id())
          .bind(3, s.statementKey())
          .add();
      refs.putIfAbsent(s.refKey(), i);
    }
    batch.execute();
    PreparedBatch definitions = handle.prepareBatch(IndexQueries.INSERT_PROFILE_DEFINITION);
    for (Map.Entry<String, Integer> e : refs.entrySet()) {
      IndexedStatement s = statements.get(e.getValue());
      definitions
          .bind(0, digest.hex())
          .bind(1, e.getKey())
          .bind(2, s.definitionKey())
          .bind(3, at)
          .bind(4, e.getValue())
          .bind(5, s.definitionId())
          .bind(6, s.algorithm())
          .bind(7, s.digest())
          .add();
    }
    definitions.execute();
    return true;
  }
}
