/**
 * The search indexes (PROJ-8): the indexed fields and statements of every stored report and the
 * purpose, requirement statements and pinned definitions of every stored profile. Written in the
 * transactions that store them; reports and profiles stored before are indexed by {@code ofc
 * migrate}. A statement is matched exactly as off-core's evaluation matches it: definition {@code
 * ArtifactRef} and JCS-equal {@code parameters}.
 */
@NullMarked
package org.openfitnessframework.off.catalogue.index;

import org.jspecify.annotations.NullMarked;
