# Sources

How the app talks to providers: the contracts in `core-domain` that every source implements, the built-in adapters in
`core-sources`, the HTTPS, retry, outage and credential rules they share, user-added custom sites, and the browser
checks that get a person past a provider's challenge.

## Owns

- The source contract (`SourceAdapter`, its optional capability interfaces, `SourceCapabilities`), how a source
  fails (`SourceAdapterException`, `SourceFailureReason`), and the registry that hands out adapters
  (`SourceAdapterRegistry`).
- The built-in adapters (`RealAdapterRegistry`): Pixiv, Danbooru and AIBooru, Gelbooru and Rule34.xxx, nhentai, Hitomi,
  Iwara, Paheal and the two KVS video sites; and the fixture adapters tests use in their place (`StubAdapterRegistry`).
- Source HTTP: the request client (`SourceHttpClient`), retries, the per-host outage record (`HostOutageTracker`),
  hidden challenge browsers (`ChallengePass`) and the gate that decides which hosts get cookies (`SiteCookieBridge`).
- Credentials: the encrypted envelope (`CredentialEnvelopeStore`), Pixiv token refresh and Pixiv login.
- Custom sites: ids (`CustomSourceIds`), the add probe (`SiteProber`), the runtime that turns profiles and keys into
  adapters (`CustomSourceRuntime`), the controller (`CustomSitesController`) and Settings › Sites.
- Browser checks (`SiteChecks`), source health, and the one catalog of source labels, headers and logos
  (`SourcePresentationCatalog`).
- The shared coroutine and diagnostics rules in `core-domain`: shared flights, single-job slots, cancellation-safe
  catching, redacted diagnostics and the main-thread work checker.
- Not owned: media clients, the spool and players ([media.md](media.md)); how profiles are stored, backed up and
  restored ([persistence.md](persistence.md)); the extension host and its sources ([series.md](series.md)); Unified
  search, Search and the feeds that call sources ([feed.md](feed.md)).

## Flow

Asking a source:

1. The app builds the built-ins once (`RealAdapterRegistry`) and `CustomSourceRuntime` builds one adapter per saved
   site from its profile and keys; `CompositeSourceAdapterRegistry` exposes both as one registry.
2. A caller gets an adapter (`SourceAdapterRegistry.adapterFor`), checks optional capabilities with an is check, and
   calls an entry point, which `sourceCall` moves onto a background dispatcher.
3. The adapter sends requests through its `SourceHttpClient`. A host the tracker holds down or rate limited fails at
   once without a request (`HostOutageTracker.ensureAvailable`); 5xx answers are retried; a 429 becomes an outage.
4. A Cloudflare challenge on a host that keeps browser cookies gets one hidden `ChallengePass`. Otherwise the failure
   reaches source health (`rememberSourceHealth`), which offers a visible browser check (`SiteChecks`).
5. The adapter parses the answer off the main thread into a `Page` whose next token comes from the raw records, or
   throws `SourceAdapterException` with a `SourceFailureReason` that the screen turns into a message.

Adding a custom site:

1. The typed address is read as HTTPS (`SiteAddress.parse`), and `SiteProber` tries each protocol family in a
   bounded, read-only probe; a match must also work through the family's real adapter.
2. A site that answers with a browser gate gets a check whose cookies reach only the host being set up.
3. Saving stores the profile and writes its keys to the encrypted envelope; the runtime rebuilds, installs the site's
   presentation, then publishes its adapter.

## Invariants

### Contracts

- Each optional capability is its own interface that a source leaves out when it cannot do it; callers find support
  by is checks on the adapter, never by a list of provider names. [0008](../adr/0008-source-adapter-contracts.md)
  [0115](../adr/0115-source-presentation-catalog.md)
- Failure throws `SourceAdapterException`; null is a successful answer whose meaning the lookup defines (the post is
  gone, no post has that hash, no comment anchor of its own). [0008](../adr/0008-source-adapter-contracts.md)
- Whether another page follows is judged on the raw record count before filtering, and `canonicalPostPage` drops
  duplicate ids while keeping provider order. [0045](../adr/0045-paging-by-raw-records.md)
- A source's `TagDialect` never changes, because saved tag keys depend on it; every custom site uses the underscore
  dialect. [0010](../adr/0010-tag-and-text-normalization.md) [0004](../adr/0004-custom-site-profiles.md)
- A tag is its source, its type and a token (`TagIdentity`): the match token across sources or against a post, the
  source key for a stored tag inside one source. Spellings of one tag count as that tag.
  [0279](../adr/0279-one-tag-identity.md)
- A source id is exactly one of built-in, custom site or extension source. `CustomSourceIds` owns every custom shape, a
  site never takes an extension's, and an extension source gets no request headers from the app.
  [0293](../adr/0293-source-id-is-builtin-custom-site-or-extension.md)
- A source declares its own query spelling, web links (`SourceLinks`), creator support, expiring video links and
  listings that omit pages, so shared code asks the adapter. [0010](../adr/0010-tag-and-text-normalization.md)
  [0240](../adr/0240-shareable-deep-links.md) [0115](../adr/0115-source-presentation-catalog.md)
  [0105](../adr/0105-feed-media-delivery.md)
- Shared modules name a source only where `config/quality/source-name-inventory.json` allows it, with the record that
  says why; the count must match exactly. [0294](../adr/0294-shared-modules-source-name-inventory.md)
- A shared comment link uses the site's own anchor for a top-level comment when it has one, else a fragment browsers
  ignore; `parseCommentTarget` returns null for any form it does not know. [0001](../adr/0001-comment-links.md)

### Calls and threads

- Every source entry point is one `sourceCall` block, run on a background dispatcher; only tests pass a
  `callContext`, and `SourceEntryPointCompletenessTest` holds that form.
  [0049](../adr/0049-source-calls-off-main-thread.md)
- Provider responses are parsed through helpers that note off-main work (`OffMainWork.note`); the checker reports
  each call site once and never throws. [0049](../adr/0049-source-calls-off-main-thread.md)
  [0073](../adr/0073-main-thread-work-checker.md)
- Cancellation stays control flow: suspend boundaries use `runCatchingPreservingCancellation`, and a failure that
  should become a message or a fallback goes through `runCatchingUnlessCallerCancelled`.
  [0002](../adr/0002-coroutine-and-diagnostics-rules.md)
- `SharedFlights` shares only overlapping requests per key and cancels one only when every waiter has left.
  [0002](../adr/0002-coroutine-and-diagnostics-rules.md)
- `Diagnostics.report` never throws or names browsing content, and `DiagnosticRedaction` strips identifying text
  before anything is stored or shared. [0002](../adr/0002-coroutine-and-diagnostics-rules.md)
- A single-job slot (`SoleJob`) records its job before starting it, whether it skips or replaces.
  [0334](../adr/0334-single-job-slots-record-before-starting.md)

### Requests

- Provider traffic is HTTPS only: media URLs are rewritten to HTTPS, cleartext is refused app-wide in
  `app/src/main/res/xml/network_security_config.xml`, and only loopback may use HTTP.
  [0048](../adr/0048-provider-media-urls.md)
- A next-page link scraped from a page is followed only on the site's own host over HTTPS (`sitePageLink`).
  [0276](../adr/0276-scraped-page-links-stay-on-their-site.md)
- A custom site's redirects are followed for a few hops, HTTPS to HTTPS on the same host and port (a host and its www
  twin count as one), so keys never leave the site; the default client never changes scheme on a redirect.
  [0051](../adr/0051-source-http-transport.md)
- Source requests lift OkHttp's per-host limit so a burst to one host is not serialized, only GETs are retried, ranged
  requests ask for identity encoding, cancellation disconnects off the caller's thread, and stray runtime exceptions
  become IO failures. [0051](../adr/0051-source-http-transport.md)
- A 429 is never retried: it becomes a rate limit on the host, and on its subdomains when a source owns it, lifted by time, or by a site test the user starts that the site answers without a 429, during which
  every source call to it fails at once, extensions' included, and no check or hidden browser runs; pictures the user
  opens whose address is known still load. Source clients record a 429 as they settle it, and one met past a redirect
  under the host that answered; media (not a card's own retry, ADR 0301), warm-up, extension and Custom Site probe clients through `RateLimitInterceptor`. [0050](../adr/0050-source-host-outages-and-challenges.md) [0051](../adr/0051-source-http-transport.md)
- One outage tracker and one set of challenge browsers serve the whole process, extensions and the app's own clients
  included, so every source shows and clears the same record. [0050](../adr/0050-source-host-outages-and-challenges.md)

### Challenges and browser checks

- For the app's own requests a hidden `ChallengePass` runs only for hosts that keep browser cookies
  (`SiteCookieBridge.keepsCookies`) and loads only the site root, while the extension host's loads the challenged
  address; none runs on the main thread or for a site whose check is on screen. [0050](../adr/0050-source-host-outages-and-challenges.md)
  [0157](../adr/0157-site-cookie-bridge.md)
- `SiteChecks` is the one visible check page for every kind of source and for a site being added: after each load it
  tests the target's own client, it taps or solves nothing, and closing it by hand completes nothing.
  [0114](../adr/0114-site-browser-checks.md)
- A browser page never receives an Authorization header, a cookie header or a source key (`browserHeaders`), and no
  WebView reads files, exposes a JavaScript bridge or hands another app's scheme to that app.
  [0114](../adr/0114-site-browser-checks.md) [0093](../adr/0093-in-app-browser-webview.md)
- An extension source's check opens the request the site refused, with the agent it refused, and passes once the
  extension's own client gets through. [0196](../adr/0196-source-health-and-browser-checks.md)

### Credentials and cookies

- Keys and tokens live only in the encrypted envelope: never in a site profile, a backup, a log, an error message or
  toString output. [0158](../adr/0158-source-credential-storage.md) [0004](../adr/0004-custom-site-profiles.md)
  [0031](../adr/0031-custom-site-profile-storage.md)
- An unreadable credential store is cleared only after the user chooses to reconnect; ordinary reads never delete
  credential material. [0158](../adr/0158-source-credential-storage.md)
- Browser cookies reach only saved custom sites, browser-verified built-ins, the Add form's setup host and the host
  whose check is on screen, plus their subdomains; every OkHttp client in the app goes through that gate.
  [0157](../adr/0157-site-cookie-bridge.md)
- A site key reaches a media request only over HTTPS on one saved site's own hosts, port and install path; installs
  that cannot be told apart get none. [0157](../adr/0157-site-cookie-bridge.md)
  [0114](../adr/0114-site-browser-checks.md)
- Pixiv token refreshes run one at a time (`PixivTokenCoordinator`) and commit only against the session revision
  they started from; an error page never ends the sign-in; the token goes only to Pixiv's API (`trustedPixivLink`).
  [0046](../adr/0046-pixiv-provider.md)
- Pixiv login stores its one-shot PKCE session before the browser opens and commits the callback uncancellably.
  [0153](../adr/0153-pixiv-pkce-login.md)

### Custom sites

- A site's id derives from its address (`CustomSourceIds`) and a stored id is authoritative, so re-adding an address
  finds its old library rows and asks before reconnecting them. [0004](../adr/0004-custom-site-profiles.md)
  [0067](../adr/0067-custom-sites-controller.md)
- The add probe is read-only and bounded (`SiteProber`), and a family match counts only once the real adapter reads a
  page (`verifyWithAdapter`); after a 429 it sends that host nothing more. [0040](../adr/0040-custom-site-probing.md) [0050](../adr/0050-source-host-outages-and-challenges.md)
- A retest that finds another family reports it and never switches to it. [0067](../adr/0067-custom-sites-controller.md)
- Removing a site clears its keys first, then its profile and opt-in, and never touches library data
  ([library.md](library.md)); Settings › Sites holds the removal back for Undo.
  [0067](../adr/0067-custom-sites-controller.md) [0148](../adr/0148-custom-sites-settings-flow.md)
- Adapters are rebuilt on every profile or key change, and a site's presentation is installed before its adapter is
  published and withdrawn after it, so an available source always has one. [0188](../adr/0188-custom-source-runtime.md)
  [0115](../adr/0115-source-presentation-catalog.md)

## Threading and lifetime

- Source calls run on a background dispatcher inside the caller's coroutine, so the caller's scope cancels them.
- `TheoriaApplication` creates the outage tracker, the challenge browsers and the cookie bridge once per process. At
  most two hidden browsers run at once, one pass per host, each WebView made and destroyed on the main thread.
- The built-in registry, the Pixiv token coordinator and the ugoira metadata cache live for the process; Hitomi's
  caches are in memory only and byte-budgeted.
- `CustomSourceRuntime` lives for the process and rebuilds on every profile or key change;
  `CustomSourceRuntime.awaitFirstBuild` returns once its first snapshot is published.
- `SiteChecks` is owned like a screen's state holder, so a check outlives Activity recreation; clearing the owner
  closes it. `rememberSourceHealth` starts the background health check once per shell without blocking startup.
- Settings › Sites commits removals and live edits (`SiteLiveEdits`) in scopes that outlive the page's owner. Pixiv
  login operations share one process-wide lock.

## Saved data

- Site profiles hold no credentials. Invalid records are skipped but written back for a newer app, and restore adds
  absent ids without the site limit (`SiteProfileRecord`, `mergeRestored`). Storage, backup and restore mechanics are
  [persistence.md](persistence.md).
- Credentials, custom-site keys and Pixiv tokens: one encrypted envelope in no-backup storage, never backed up; a
  newer build's format reads as unsupported, never as corrupt.
- The Pixiv PKCE attempt is stored encrypted until its callback is consumed.
- A verified built-in site's browser agent is kept per host (`BuiltInAgentStore`); cookies stay in the WebView's store,
  and `SiteCookieBridge.forget` drops a removed site's.
- Active rate limits (host, expiry and whether subdomains count) are kept in no-backup storage and restored before any startup source request, with
  their original expiry (`persistRateLimits`). [0315](../adr/0315-rate-limits-survive-restart.md)
- Not saved: other outages, challenge state, latched fork quirks, and Hitomi's page tokens and caches.

## More decisions

- Provider adapters: Danbooru [0041](../adr/0041-danbooru-adapter.md), Gelbooru and its forks
  [0042](../adr/0042-gelbooru-adapter.md), Hitomi [0043](../adr/0043-hitomi-provider.md), nhentai
  [0044](../adr/0044-nhentai-adapter.md), Pixiv [0046](../adr/0046-pixiv-provider.md), KVS video sites
  [0052](../adr/0052-kvs-site-scraping.md), Paheal [0053](../adr/0053-paheal-source-limits.md)
- Parser compatibility with providers and older encodings: [0054](../adr/0054-source-parsing-compat.md)
- Tag spelling and text decoding per provider: [0010](../adr/0010-tag-and-text-normalization.md); tags naming a series: [0326](../adr/0326-tags-that-name-a-series.md)
- Card renditions per provider: [0048](../adr/0048-provider-media-urls.md)
- Provider health probes and their public output: [0047](../adr/0047-provider-health-probes.md)

## Code map

- `core-domain/src/main/kotlin/com/theoriacodex/domain/adapter/`: `SourceAdapter`, `SourceAdapterRegistry.adapterFor`,
  `SourceCapabilities`, `Page`, `SourceAdapterException`, `SourceFailureReason`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/source/`, `tags/`, `encoding/`, `links/`,
  `model/CommentLinks.kt`: `CustomSourceIds`, `SiteAddress.parse`, `SiteProfile`, `TagDialect`, `TagIdentity`,
  `pixivSearchToken`, `SourceLinks`, `parseCommentTarget`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/coroutines/`, `diagnostics/`: `SharedFlights`, `SoleJob`,
  `runCatchingPreservingCancellation`, `runCatchingUnlessCallerCancelled`, `Diagnostics.report`, `DiagnosticRedaction`,
  `OffMainWork.note`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/common/`: `sourceCall`, `canonicalPostPage`, `httpsMediaUrl`,
  `sitePageLink`, `htmlFragmentToText`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/`: `SourceHttpClient`, `DefaultSourceHttpClient`,
  `HostOutageTracker.ensureAvailable`, `RateLimitInterceptor`, `ChallengePass`, `ChallengeBrowsers`, `SiteHealthCheck`, `RequestPacer`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/custom/`: `SiteProber`, `SiteFamilyRegistry`,
  `verifyWithAdapter`, `CustomSiteHttpClient`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/credentials/`, `pixiv/`: `SessionBoundSourceCredentials`,
  `PixivTokenCoordinator`, `trustedPixivLink`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/RealAdapterRegistry.kt`, `danbooru/`, `gelbooru/`, `hitomi/`,
  `nhentai/`, `iwara/`, `rule34/`, `media/`: `RealAdapterRegistry`, `DanbooruSourceAdapter`, `GelbooruSourceAdapter`,
  `HitomiSourceAdapter`, `NhentaiSourceAdapter`, `IwaraSourceAdapter`, `KvsVideoSourceAdapter`,
  `Rule34PahealSourceAdapter`, `callContext`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/health/`: `ProviderHealthStatus`,
  `ChallengeObservingHttpClient`, `publicSafeSummaryLines`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/SourceEntryPointCompletenessTest.kt`:
  `SourceEntryPointCompletenessTest`
- `core-stubs/src/main/`: `StubAdapterRegistry`, `JsonStubSourceAdapter`, `StubScenarioPreset`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/interceptor/CloudflareInterceptor.kt`:
  `CloudflareInterceptor`
- `app/src/main/java/com/theoriacodex/app/di/CustomSourceRuntime.kt`, `CompositeSourceAdapterRegistry.kt`,
  `CustomSitesControllerImpl.kt`, `PersistedRateLimits.kt`: `CustomSourceRuntime.awaitFirstBuild`,
  `CompositeSourceAdapterRegistry`, `CustomSitesControllerImpl`, `persistRateLimits`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`, `ui/SiteCheckTargets.kt`, `ui/TheoriaApp.kt`:
  `TheoriaApplication`, `siteCheckTarget`, `rememberSourceHealth`
- `app-logic/src/main/kotlin/com/theoriacodex/app/customsites/`, `diagnostics/`: `CustomSitesController`,
  `MainThreadWorkChecker`, `ViolationLedger`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/`: `SiteChecks`, `retryWhenVerified`,
  `SourcePresentationCatalog.installCustom`, `creatorBrowsing`, `mediaLookupSources`
- `media-kit/src/main/kotlin/com/theoriacodex/app/network/WebViewChallengeBrowser.kt`, `AndroidBrowserCookieStore.kt`,
  `RefusedMediaKeyRetry.kt`: `WebViewChallengeBrowser`, `browserHeaders`, `AndroidBrowserCookieStore`,
  `RefusedMediaKeyRetry`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/BrowserPage.kt`: `BrowserPage`, `rememberBrowserState`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/sites/`, `sourceauth/`, `customsites/`:
  `CustomSitesViewModel`, `SiteLiveEdits`, `CredentialEnvelopeStore`, `RecoverableSourceCredentialsStore`,
  `PixivPkceController`, `SiteCookieBridge.keepsCookies`, `SiteCookieBridge.forget`, `BuiltInAgentStore`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SiteProfileRecords.kt`, `SiteProfileRepository.kt`:
  `SiteProfileRecord`, `mergeRestored`
