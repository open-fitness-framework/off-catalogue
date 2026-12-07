@import org.openfitnessframework.off.catalogue.server.pages.Views.ReportView
@param ReportView page
@template.layout(layout = page.layout(), content = @`
<h1 class="mono">${page.id()}</h1>
@template.partials.chips(held = page.held())
@if(page.equivocation())
<div class="notice">
<p>The issuer has stored another report with the same id and different content.</p>
@if(!page.variants().isEmpty())
<ul>
@for(var v : page.variants())
<li><a class="mono" href="${v.href()}">${v.hex()}</a> <span class="small">stored ${v.storedAt()}</span></li>
@endfor
</ul>
@endif
@if(page.moreVariantsUrl() != null)
<p><a href="${page.moreVariantsUrl()}">All digests of this id (API, JSON)</a></p>
@endif
</div>
@endif
<section class="panel" aria-label="Report">
<dl class="meta">
<dt>id</dt><dd class="mono">${page.id()}</dd>
<dt>Issuer</dt><dd><a class="mono" href="${page.issuerHref()}">${page.issuer()}</a></dd>
<dt>kid</dt><dd class="mono">${page.kid()}</dd>
@for(var t : page.times())
<dt>${t.label()}</dt><dd class="mono">${t.value()}</dd>
@endfor
@template.partials.held(held = page.held())
</dl>
</section>
<h2>Subject binding</h2>
<section class="panel" aria-label="Subject binding">
<dl class="meta">
<dt>assetId</dt><dd class="mono">${page.binding().assetId()}</dd>
<dt>representationId</dt><dd class="mono">${page.binding().representationId()}</dd>
<dt>snapshotId</dt><dd class="mono">${page.binding().snapshotId()}</dd>
<dt>digestKind</dt><dd class="mono">${page.binding().digestKind()}</dd>
<dt>digest</dt><dd class="mono">${page.binding().digestAlgorithm()}:${page.binding().digest()}</dd>
</dl>
</section>
<h2>Statements</h2>
@if(page.statements().isEmpty())
<p class="empty">The report has no records.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Record</th><th scope="col">Definition</th><th scope="col">Parameters</th><th scope="col">Result</th></tr></thead>
<tbody>
@for(var s : page.statements())
<tr>
<td data-label="Record"><span class="mono">${s.id() == null ? "–" : s.id()}</span>
@if(s.kind() != null)
<br><span class="small">${s.kind()}</span>
@endif
</td>
<td data-label="Definition"><a class="mono" href="${s.definitionHref()}">${s.definitionId()}</a><br><span class="mono small">sha-256:${s.definitionDigest()}</span></td>
<td data-label="Parameters"><pre>${s.parameters()}</pre></td>
<td data-label="Result">
@if(s.result().isEmpty() && s.details() == null)
–
@else
@if(!s.result().isEmpty())
<dl class="result">
@for(var m : s.result())
<dt>${m.label()}</dt>
@if(m.mono())
<dd class="mono">${m.value()}</dd>
@else
<dd>${m.value()}</dd>
@endif
@endfor
</dl>
@endif
@if(s.details() != null)
<details><summary>details</summary><pre>${s.details()}</pre></details>
@endif
@endif
</td>
</tr>
@endfor
</tbody>
</table>
</div>
@endif
<h2>Method and evidence</h2>
@if(page.refs().isEmpty())
<p class="empty">The report names no method or evidence.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Role</th><th scope="col">id</th><th scope="col">Digest</th></tr></thead>
<tbody>
@for(var r : page.refs())
<tr>
<td data-label="Role">${r.role()}</td>
<td data-label="id" class="mono">${r.id()}</td>
<td data-label="Digest" class="mono">
@if(r.href() != null)
<a href="${r.href()}">${r.algorithm()}:${r.digest()}</a>
@else
${r.algorithm()}:${r.digest()} <span class="note">(not held by this catalogue)</span>
@endif
</td>
</tr>
@endfor
</tbody>
</table>
</div>
@endif
<h2 id="payload-title">Payload</h2>
<p class="small">Readable view, the artifact is the stored bytes.</p>
<div class="panel" role="region" aria-labelledby="payload-title"><pre>${page.payload()}</pre></div>
<p><a class="btn btn--secondary" href="${page.held().download()}">Download the JWS</a></p>
`)
