@import org.openfitnessframework.off.catalogue.server.pages.Views.DefinitionsView
@param DefinitionsView page
@template.layout(layout = page.layout(), content = @`
<h1>Definitions</h1>
<form class="search" method="get" action="${page.layout().url("/definitions")}">
<div class="fields">
<div class="field"><label for="kind">Kind</label><select id="kind" name="kind"><option value="">Any</option><option value="test" selected="${"test".equals(page.kind())}">test</option><option value="measurement" selected="${"measurement".equals(page.kind())}">measurement</option></select></div>
<div class="field"><label for="prefix">id starts with</label><input type="text" id="prefix" name="prefix" value="${page.prefix()}" spellcheck="false" autocomplete="off"></div>
</div>
<div class="check"><input type="checkbox" id="withdrawn" name="withdrawn" value="include" checked="${page.withdrawn()}"><label for="withdrawn">Include withdrawn</label></div>
<div class="actions"><button class="btn btn--primary" type="submit">Show definitions</button></div>
</form>
@if(page.rows().isEmpty())
<p class="empty">No definition matches these filters.</p>
@else
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Name</th><th scope="col">id</th><th scope="col">Version</th><th scope="col">Kind</th></tr></thead>
<tbody>
@for(var row : page.rows())
<tr>
<td data-label="Name"><a href="${row.href()}">${row.name()}</a>
@if(row.withdrawnAt() != null)
<span class="chip">withdrawn</span>
@endif
</td>
<td data-label="id" class="mono">${row.id()}</td>
<td data-label="Version" class="mono">${row.version()}</td>
<td data-label="Kind">${row.kind()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
@template.partials.pager(pager = page.pager())
@endif
`)
