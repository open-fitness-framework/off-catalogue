@import org.openfitnessframework.off.catalogue.server.pages.Views.Versions
@param Versions versions
<h2>Versions of this id</h2>
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Version</th><th scope="col">Digest</th><th scope="col">storedAt</th></tr></thead>
<tbody>
@for(var row : versions.rows())
<tr>
<td data-label="Version">
@if(row.current())
<strong>${row.version() == null ? "–" : row.version()}</strong> <span class="note">(this page)</span>
@else
<a href="${row.href()}">${row.version() == null ? "(no version)" : row.version()}</a>
@endif
@if(row.withdrawnAt() != null)
<span class="chip">withdrawn</span>
@endif
</td>
<td data-label="Digest" class="mono">${row.hex()}</td>
<td data-label="storedAt" class="mono">${row.storedAt()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
@if(versions.moreUrl() != null)
<p class="pager"><a href="${versions.moreUrl()}">All versions (API, JSON)</a></p>
@endif
