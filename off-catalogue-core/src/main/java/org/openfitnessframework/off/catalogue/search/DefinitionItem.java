package org.openfitnessframework.off.catalogue.search;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.catalogue.store.Sha256;

/**
 * One assertion definition of the definitions list (PROJ-15 AC-1).
 *
 * @param id the definition {@code id}
 * @param digest the digest of the stored document
 * @param storedAt when the id + digest pair was stored
 * @param version the definition {@code version}
 * @param name the definition {@code name}
 * @param kind {@code test} or {@code measurement}
 * @param withdrawnAt when the definition was withdrawn from search (PROJ-12), or null
 */
public record DefinitionItem(
    String id,
    Sha256 digest,
    Instant storedAt,
    String version,
    String name,
    String kind,
    @Nullable Instant withdrawnAt) {}
