@import org.openfitnessframework.off.catalogue.server.pages.Views.ReportsView
@param ReportsView page
@template.layout(layout = page.layout(), content = @`
<h1>Reports</h1>
<form class="search" method="get" action="${page.layout().url("/reports")}">
<div class="fields">
<div class="field"><label for="snapshotId">Snapshot id</label><input type="text" id="snapshotId" name="snapshotId" value="${page.filters().snapshotId()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="assetId">Asset id</label><input type="text" id="assetId" name="assetId" value="${page.filters().assetId()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="representationId">Representation id</label><input type="text" id="representationId" name="representationId" value="${page.filters().representationId()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="digest">Subject digest</label><input type="text" id="digest" name="digest" value="${page.filters().digest()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="digestKind">Digest kind</label><select id="digestKind" name="digestKind"><option value="">Any</option><option value="content" selected="${"content".equals(page.filters().digestKind())}">content</option><option value="manifest" selected="${"manifest".equals(page.filters().digestKind())}">manifest</option></select><span class="hint">Only together with a digest</span></div>
<div class="field"><label for="issuer">Issuer</label><input type="text" id="issuer" name="issuer" value="${page.filters().issuer()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="definition">Definition id</label><input type="text" id="definition" name="definition" value="${page.filters().definition()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="definitionDigest">Definition digest</label><input type="text" id="definitionDigest" name="definitionDigest" value="${page.filters().definitionDigest()}" spellcheck="false" autocomplete="off"><span class="hint">Only with a definition id</span></div>
<div class="field"><label for="parameters">Parameters (JSON object)</label><input type="text" id="parameters" name="parameters" value="${page.filters().parameters()}" spellcheck="false" autocomplete="off"><span class="hint">Only with a definition id</span></div>
<div class="field"><label for="profile">Profile id</label><input type="text" id="profile" name="profile" value="${page.filters().profile()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="profileDigest">Profile digest</label><input type="text" id="profileDigest" name="profileDigest" value="${page.filters().profileDigest()}" spellcheck="false" autocomplete="off"><span class="hint">Together with a profile id</span></div>
</div>
<div class="check"><input type="checkbox" id="withdrawn" name="withdrawn" value="include" checked="${page.filters().withdrawn()}"><label for="withdrawn">Include withdrawn</label></div>
<div class="actions"><button class="btn btn--primary" type="submit">Find reports</button></div>
</form>
<div class="notice"><p>The reports listed are candidates for an evaluation, newest stored first. The catalogue does not judge them; negative reports are listed like any other.</p></div>
@if(page.rows().isEmpty())
<p class="empty">No report matches these filters.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Snapshot</th><th scope="col">Issuer</th><th scope="col">issuedAt</th><th scope="col">validFrom</th><th scope="col">validUntil</th>
@if(page.withProfile())
<th scope="col">Matched requirements</th>
@endif
</tr></thead>
<tbody>
@for(var row : page.rows())
<tr>
<td data-label="Snapshot"><a class="mono" href="${row.href()}">${row.snapshotId()}</a>
@if(row.withdrawnAt() != null)
<span class="chip">withdrawn</span>
@endif
@if(row.equivocation())
<br><span class="note">Equivocating variant: the issuer stored another report with this id and different content.</span>
@endif
</td>
<td data-label="Issuer"><a class="mono" href="${row.issuerHref()}">${row.issuer()}</a></td>
<td data-label="issuedAt" class="mono">${row.issuedAt()}</td>
<td data-label="validFrom" class="mono">${row.validFrom()}</td>
<td data-label="validUntil" class="mono">${row.validUntil() == null ? "–" : row.validUntil()}</td>
@if(page.withProfile())
<td data-label="Matched requirements" class="mono">${row.matches().isEmpty() ? "–" : String.join(", ", row.matches())}</td>
@endif
</tr>
@endfor
</tbody>
</table>
</div>
@template.partials.pager(pager = page.pager())
@endif
`)
