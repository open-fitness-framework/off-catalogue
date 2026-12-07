@import org.openfitnessframework.off.catalogue.server.pages.Views.Pager
@param Pager pager
@if(pager.url() != null)
<p class="pager"><a class="btn btn--secondary" href="${pager.url()}" rel="next">Next page</a></p>
@endif
