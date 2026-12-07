@import org.openfitnessframework.off.catalogue.server.pages.Views.DefinitionView
@param DefinitionView page
@template.layout(layout = page.layout(), content = @`
<h1>${page.name()}</h1>
@template.partials.chips(held = page.held(), version = page.version())
<section class="panel" aria-label="Metadata">
<dl class="meta">
<dt>id</dt><dd class="mono">${page.id()}</dd>
<dt>Version</dt><dd class="mono">${page.version()}</dd>
<dt>Name</dt><dd>${page.name()}</dd>
<dt>Kind</dt><dd>${page.kind()}</dd>
@for(var m : page.members())
<dt>${m.label()}</dt>
@if(m.mono())
<dd class="mono">${m.value()}</dd>
@else
<dd>${m.value()}</dd>
@endif
@endfor
@template.partials.held(held = page.held())
</dl>
</section>
<h2>Parameter schema</h2>
@if(page.parameterSchema() == null)
<p class="empty">The document states no parameter schema.</p>
@else
<div class="panel"><pre>${page.parameterSchema()}</pre></div>
@endif
<h2>Profiles that pin this definition</h2>
@if(page.profiles().isEmpty())
<p class="empty">No profile pins this digest.</p>
@else
@template.partials.profilerows(rows = page.profiles())
@if(page.moreProfilesUrl() != null)
<p class="pager"><a href="${page.moreProfilesUrl()}">All profiles that pin it</a></p>
@endif
@endif
<h2>Reports</h2>
<p><a href="${page.reportsUrl()}">Reports with records for this definition</a></p>
@template.partials.versions(versions = page.versions())
`)
