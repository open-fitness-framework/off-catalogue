@import org.openfitnessframework.off.catalogue.server.pages.Views.ErrorView
@param ErrorView page
@template.layout(layout = page.layout(), content = @`
<h1>${page.status()} ${page.layout().title()}</h1>
<div class="error">
<p>${page.detail()}</p>
<p>Problem code: <code>${page.code()}</code></p>
@if(page.deletedAt() != null)
<p>Deleted at: <span class="mono">${page.deletedAt()}</span></p>
@endif
@if(page.reason() != null)
<p>Reason category: <span class="mono">${page.reason()}</span></p>
@endif
</div>
<p><a href="${page.layout().url("/")}">Back to the start page</a></p>
`)
