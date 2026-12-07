@import org.openfitnessframework.off.catalogue.server.pages.Views.ProfilesView
@param ProfilesView page
@template.layout(layout = page.layout(), content = @`
<h1>Profiles</h1>
<form class="search" method="get" action="${page.layout().url("/profiles")}">
<div class="fields">
<div class="field"><label for="purpose">Purpose id</label><input type="text" id="purpose" name="purpose" value="${page.purpose()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="definition">Definition id a requirement pins</label><input type="text" id="definition" name="definition" value="${page.definition()}" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="definitionDigest">Definition digest</label><input type="text" id="definitionDigest" name="definitionDigest" value="${page.definitionDigest()}" spellcheck="false" autocomplete="off"><span class="hint">Optional, only with a definition id</span></div>
</div>
<div class="check"><input type="checkbox" id="withdrawn" name="withdrawn" value="include" checked="${page.withdrawn()}"><label for="withdrawn">Include withdrawn</label></div>
<div class="actions"><button class="btn btn--primary" type="submit">Show profiles</button></div>
</form>
@if(page.rows().isEmpty())
<p class="empty">No profile matches these filters.</p>
@else
@template.partials.profilerows(rows = page.rows())
@template.partials.pager(pager = page.pager())
@endif
`)
