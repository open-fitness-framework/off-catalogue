@import org.openfitnessframework.off.catalogue.server.pages.Views.IssuersView
@param IssuersView page
@template.layout(layout = page.layout(), content = @`
<h1>Issuers</h1>
<p>The issuers that have reports in this catalogue. Being listed implies no trust: confirm an issuer's keys out of band before you pin them.</p>
<form class="search" method="get" action="${page.layout().url("/issuers")}">
<div class="fields">
<div class="field"><label for="prefix">Issuer URI starts with</label><input type="text" id="prefix" name="prefix" value="${page.prefix()}" spellcheck="false" autocomplete="off"></div>
</div>
<div class="actions"><button class="btn btn--primary" type="submit">Show issuers</button></div>
</form>
@if(page.rows().isEmpty())
<p class="empty">No issuer matches this filter.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Issuer</th><th scope="col">lastReportAt</th><th scope="col">reportCount</th></tr></thead>
<tbody>
@for(var row : page.rows())
<tr>
<td data-label="Issuer"><a class="mono" href="${row.href()}">${row.issuer()}</a></td>
<td data-label="lastReportAt" class="mono">${row.lastReportAt()}</td>
<td data-label="reportCount">${row.reportCount()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
@template.partials.pager(pager = page.pager())
@endif
`)
