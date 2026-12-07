@import org.openfitnessframework.off.catalogue.server.pages.Views.IssuerView
@param IssuerView page
@template.layout(layout = page.layout(), content = @`
<h1 class="mono">${page.issuer()}</h1>
<div class="notice"><p>Being listed implies no trust. The directory is filled from stored reports only; confirm the issuer's keys out of band before you pin them.</p></div>
<section class="panel" aria-label="Directory entry">
<dl class="meta">
<dt>Issuer</dt><dd class="mono">${page.issuer()}</dd>
<dt>JWKS</dt><dd><a class="mono" href="${page.jwksUrl()}" rel="external nofollow noreferrer">${page.jwksUrl()}</a></dd>
<dt>firstReportAt</dt><dd class="mono">${page.firstReportAt()}</dd>
<dt>lastReportAt</dt><dd class="mono">${page.lastReportAt()}</dd>
<dt>reportCount</dt><dd>${page.reportCount()}</dd>
</dl>
</section>
<p><a href="${page.reportsUrl()}">Reports of this issuer</a></p>
<h2>Keys used</h2>
@if(page.kids().isEmpty())
<p class="empty">No key is recorded for this issuer.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">kid</th><th scope="col">firstReportAt</th><th scope="col">lastReportAt</th></tr></thead>
<tbody>
@for(var kid : page.kids())
<tr>
<td data-label="kid" class="mono">${kid.kid()}</td>
<td data-label="firstReportAt" class="mono">${kid.firstReportAt()}</td>
<td data-label="lastReportAt" class="mono">${kid.lastReportAt()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
@if(page.kidsTruncated())
<p class="note">The issuer used more keys; the most recently used are listed.</p>
@endif
@endif
`)
