@import org.openfitnessframework.off.catalogue.server.pages.Layout
@import gg.jte.Content
@param Layout layout
@param Content content
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${layout.title()} · OFF Catalogue</title>
<link rel="stylesheet" href="${layout.url("/static/ofc.css")}">
<link rel="icon" href="${layout.url("/static/logo.svg")}" type="image/svg+xml">
</head>
<body>
<a class="skip-link" href="#main">Skip to content</a>
<header class="site-header">
<div class="wrap site-header__row">
<a class="brand" href="${layout.url("/")}"><img src="${layout.url("/static/logo.svg")}" alt="" width="36" height="36"><span>OFF Catalogue</span></a>
<nav aria-label="Main">
<ul class="nav">
<li><a href="${layout.url("/profiles")}" aria-current="${layout.current("profiles")}">Profiles</a></li>
<li><a href="${layout.url("/definitions")}" aria-current="${layout.current("definitions")}">Definitions</a></li>
<li><a href="${layout.url("/issuers")}" aria-current="${layout.current("issuers")}">Issuers</a></li>
<li><a href="${layout.url("/reports")}" aria-current="${layout.current("reports")}">Reports</a></li>
</ul>
</nav>
</div>
</header>
<main id="main" class="page">
<div class="wrap">
${content}
</div>
</main>
<footer class="site-footer">
<div class="wrap">
<ul>
<li><a href="${layout.url("/openapi.json")}">OpenAPI document</a></li>
<li><a href="${layout.url("/dcat")}">DCAT view</a></li>
<li><a href="${Layout.SPECIFICATION_URL}">OFF specification</a></li>
<li><a href="${layout.url("/static/fonts/README.txt")}">Font licences</a></li>
<li><a href="${layout.url("/static/LOGO-LICENSE.txt")}">Logo licence</a></li>
</ul>
<p>This catalogue makes no claims about validity, trust or fitness.</p>
@if(layout.operator().any())
<div class="operator">
@if(layout.operator().name() != null)
<p>Operated by
@if(layout.operator().url() != null)
<a href="${layout.operator().url()}">${layout.operator().name()}</a>
@else
${layout.operator().name()}
@endif
</p>
@elseif(layout.operator().url() != null)
<p>Operator: <a href="${layout.operator().url()}">${layout.operator().url()}</a></p>
@endif
<ul>
@if(layout.operator().email() != null)
<li>Contact: <a href="${layout.operator().mailto()}">${layout.operator().email()}</a></li>
@endif
@if(layout.operator().legalNoticeUrl() != null)
<li><a href="${layout.operator().legalNoticeUrl()}">Legal notice</a></li>
@endif
@if(layout.operator().privacyUrl() != null)
<li><a href="${layout.operator().privacyUrl()}">Privacy</a></li>
@endif
</ul>
</div>
@endif
</div>
</footer>
</body>
</html>
