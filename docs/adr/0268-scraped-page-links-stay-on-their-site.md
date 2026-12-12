# 0268. Scraped next-page links stay on their own site over HTTPS

Status: Accepted

## Context

KVS sites and Paheal page through URLs read from their own markup (`data-block-next`, a pager's "Next" link, an RSS `atom:link`), and the adapter hands that URL back as the page token. A page token is opaque to the rest of the app, so whatever the markup or a stored token names is requested with the site's headers. A relative link was passed through unresolved, an `http:` link was followed in the clear, and a link or token naming another host was fetched.

## Decision

- `sitePageLink` resolves a scraped link against the site's base URL, upgrades it to HTTPS, and keeps it only when its host is the site's host or a subdomain of it (`HostOutageTracker.hostBelongsToSite`) on the default port. Any other link means there is no next page.
- `search` passes a page token through `requireSitePageLink` before requesting it: a token that names another host fails with `PARSE` and is never requested.

## Consequences

A site that moves paging to another host loses its next page until its base URL changes. Other scraped sources that page through raw URLs should use the same pair.

## Applies to

- `core-sources/src/main/kotlin/com/theoriacodex/sources/common/SitePageLinks.kt`: `sitePageLink`, `requireSitePageLink`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/KvsVideoSourceAdapter.kt`: `search`, `nextPageToken`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapter.kt`: `search`, `parseRssPage`, `parseHtmlSearchPage`

## Guarded by

- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34GenSourceAdapterTest.kt`: `next page links stay on rule34gen over https and an off-site token is refused before any request (ADR 0268)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34VideoSourceAdapterTest.kt`: `a page token is requested on rule34video over https and an off-site token is refused before any request (ADR 0268)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapterTest.kt`: `next links stay on paheal over https and an off-site token is refused before any request (ADR 0268)`
