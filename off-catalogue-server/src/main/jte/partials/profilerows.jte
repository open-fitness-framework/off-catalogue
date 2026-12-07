@import org.openfitnessframework.off.catalogue.server.pages.Views.ProfileRow
@import java.util.List
@param List<ProfileRow> rows
<div class="table-wrap">
<table>
<thead><tr><th scope="col">Name</th><th scope="col">id</th><th scope="col">Version</th><th scope="col">Purpose</th></tr></thead>
<tbody>
@for(var row : rows)
<tr>
<td data-label="Name"><a href="${row.href()}">${row.name()}</a>
@if(row.withdrawnAt() != null)
<span class="chip">withdrawn</span>
@endif
</td>
<td data-label="id" class="mono">${row.id()}</td>
<td data-label="Version" class="mono">${row.version()}</td>
<td data-label="Purpose" class="mono">${row.purposeId()}</td>
</tr>
@endfor
</tbody>
</table>
</div>
