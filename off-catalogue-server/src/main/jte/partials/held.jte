@import org.openfitnessframework.off.catalogue.server.pages.Views.Held
@param Held held
<dt>Digest</dt><dd class="mono">sha-256:${held.hex()}</dd>
<dt>Media type</dt><dd class="mono">${held.mediaType()}</dd>
<dt>Size</dt><dd>${held.size()}</dd>
<dt>storedAt</dt><dd class="mono">${held.storedAt()}</dd>
@if(held.publisherLabel() != null)
<dt>Published by</dt><dd>${held.publisherLabel()}</dd>
@endif
@if(held.withdrawnAt() != null)
<dt>withdrawnAt</dt><dd class="mono">${held.withdrawnAt()} <span class="note">(withdrawn from search by its publisher; not a revocation)</span></dd>
@endif
<dt>Bytes</dt><dd><a href="${held.download()}">Download the exact bytes</a></dd>
