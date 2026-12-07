@import org.openfitnessframework.off.catalogue.server.pages.Views.HomeView
@param HomeView page
@template.layout(layout = page.layout(), content = @`
<h1>OFF Catalogue</h1>
<p class="lead">The OFF Catalogue (OFC) is the repository and discovery service of the Open Fitness Framework: it stores fitness profiles, assertion definitions, signed reports and the artifacts they pin exactly as they were published, and finds the reports about a data snapshot. Search results are candidates for an evaluation; the catalogue makes no decisions.</p>
<h2 id="search-title">Find reports for a snapshot</h2>
<form class="search" method="get" action="${page.layout().url("/reports")}" aria-labelledby="search-title">
<div class="fields">
<div class="field"><label for="snapshotId">Snapshot id</label><input type="text" id="snapshotId" name="snapshotId" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="assetId">Asset id</label><input type="text" id="assetId" name="assetId" spellcheck="false" autocomplete="off"></div>
<div class="field"><label for="digest">Subject digest</label><input type="text" id="digest" name="digest" spellcheck="false" autocomplete="off"><span class="hint">64 lowercase hexadecimal characters</span></div>
<div class="field"><label for="digestKind">Digest kind</label><select id="digestKind" name="digestKind"><option value="">Any</option><option value="content">content</option><option value="manifest">manifest</option></select><span class="hint">Only together with a digest</span></div>
</div>
<div class="actions"><button class="btn btn--primary" type="submit">Find reports</button></div>
</form>
<h2>Browse</h2>
<ul class="links">
<li><a href="${page.layout().url("/profiles")}">Profiles<span>Fitness profiles with their requirements</span></a></li>
<li><a href="${page.layout().url("/definitions")}">Definitions<span>Assertion definitions and their parameters</span></a></li>
<li><a href="${page.layout().url("/issuers")}">Issuers<span>Issuers of stored reports and their keys</span></a></li>
<li><a href="${page.layout().url("/reports")}">Reports<span>Signed reports by snapshot, issuer or definition</span></a></li>
</ul>
`)
