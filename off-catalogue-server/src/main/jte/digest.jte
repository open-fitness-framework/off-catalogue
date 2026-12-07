@import org.openfitnessframework.off.catalogue.server.pages.Views.DigestView
@param DigestView page
@template.layout(layout = page.layout(), content = @`
<h1 class="mono">${page.held().hex()}</h1>
@template.partials.chips(held = page.held())
<section class="panel" aria-label="Metadata">
<dl class="meta">
<dt>Artifact type</dt><dd>${page.held().artifactType()}</dd>
@template.partials.held(held = page.held())
</dl>
</section>
<h2>Ids</h2>
@if(page.ids().isEmpty())
<p class="empty">This artifact is held without an id.</p>
@else
<ul>
@for(var id : page.ids())
<li class="mono">${id}</li>
@endfor
</ul>
@if(page.idsTruncated())
<p class="note">It is held under more ids; the first are listed.</p>
@endif
@endif
`)
