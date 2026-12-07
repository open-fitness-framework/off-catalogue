@import org.openfitnessframework.off.catalogue.server.pages.Views.Held
@param Held held
@param String version = null
<div class="chips">
<span class="chip">${held.artifactType()}</span>
@if(version != null)
<span class="chip">version ${version}</span>
@endif
@if(held.withdrawnAt() != null)
<span class="chip">withdrawn</span>
@endif
</div>
