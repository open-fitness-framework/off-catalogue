@import org.openfitnessframework.off.catalogue.server.pages.Views.ProfileView
@param ProfileView page
@template.layout(layout = page.layout(), content = @`
<h1>${page.name()}</h1>
@template.partials.chips(held = page.held(), version = page.version())
<section class="panel" aria-label="Metadata">
<dl class="meta">
<dt>id</dt><dd class="mono">${page.id()}</dd>
<dt>Version</dt><dd class="mono">${page.version()}</dd>
<dt>Name</dt><dd>${page.name()}</dd>
<dt>Purpose</dt><dd><span class="mono">${page.purposeId()}</span>
@if(page.purposeDescription() != null)
<br>${page.purposeDescription()}
@endif
</dd>
@template.partials.held(held = page.held())
</dl>
</section>
<h2 id="snapshot-title">Reports for a snapshot</h2>
<form class="search" method="get" action="${page.reportsAction()}" aria-labelledby="snapshot-title">
<input type="hidden" name="profile" value="${page.id()}">
<input type="hidden" name="profileDigest" value="${page.held().hex()}">
<div class="fields">
<div class="field"><label for="snapshotId">Snapshot id</label><input type="text" id="snapshotId" name="snapshotId" spellcheck="false" autocomplete="off"><span class="hint">Lists the reports with records for this profile's requirements</span></div>
</div>
<div class="actions"><button class="btn btn--primary" type="submit">Find reports</button></div>
</form>
<h2>Requirements</h2>
@if(page.requirements().isEmpty())
<p class="empty">This profile has no requirements.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Requirement</th><th scope="col">Definition</th><th scope="col">Parameters</th><th scope="col">Condition</th></tr></thead>
<tbody>
@for(var r : page.requirements())
<tr>
<td data-label="Requirement"><span class="mono">${r.id()}</span>
@if(r.description() != null)
<br><span class="small">${r.description()}</span>
@endif
</td>
<td data-label="Definition"><a class="mono" href="${r.definitionHref()}">${r.definitionId()}</a><br><span class="mono small">sha-256:${r.definitionDigest()}</span></td>
<td data-label="Parameters"><pre>${r.parameters()}</pre></td>
<td data-label="Condition" class="mono">${r.condition() == null ? "–" : r.condition()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
@endif
@template.partials.versions(versions = page.versions())
`)
