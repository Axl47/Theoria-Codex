# 0057. Extensions get a Mihon-like HTTP client that shares browser cookies and never lets a challenge page through

Status: Accepted

## Context

Extensions are written against Mihon's client and many keep sessions in cookies. A clearance cookie from a browser check is only accepted from the address it was earned from. Extensions parse whatever answer they get, so a challenge page reaching them would be misread as content.

## Decision

- `extensionClient` derives from `AppHttpClients.extensions` ([0102](0102-app-http-clients.md)), so extension calls, covers and pages inherit the app's connection pool, its IPv4/IPv6 handling (racing and `ConnectionMemory`'s judgement) and, in debug builds, its traffic count (`NetworkUsage.Stack.EXTENSION`). The pool is one idle limit for everything, but OkHttp reuses a connection only between clients with the same DNS, so an app request and an extension request to one host still open their own.
- Four things are deliberately not inherited. The base's application interceptors are cleared, leaving Mihon's three in Mihon's order, with the rate-limit refusal (ADR 0050) ahead of the user agent so a held host is refused before any connection. The timeouts are Mihon's. The cookies are the system browser's for every host, deliberately not limited to hosts the app's clients may send browser cookies to (`SiteCookieBridge`), because extension code runs in the app's process and could read the store anyway. The `Dispatcher` is its own, because the app's video and media clients wait on the base's slots and a hung extension call can hold one for two minutes. The base's DNS is wrapped in `BrowserAddressDns` for every host.
- Extension connections teach `ConnectionMemory` which address family works, but their hosts stay out of its recent hosts (`withoutRecentHosts`): covers and pages come from many CDNs, which would push the app's own hosts out of the twelve that `warmRecentHosts` connects to at launch, and that warm-up would send third-party sites requests without their cookies.
- The base is a function, read when the first extension loads, because `AppHttpClients` is built with the extension host's image interceptor and so exists only after the host is attached.
- `CloudflareInterceptor` tries a hidden pass, then records a standing challenge in `outages` with the refused request and agent and fails as `HostUnavailableException`; the source shows as needing browser verification and the check page passes it with that agent. While a record lasts, or the host is rate limited (`holdsOffChallengePass`), no hidden pass is tried and the record is not renewed, so it still expires on time; a successful answer clears it; a record another client made without the request gains this one's.
- Non-challenge refusals (403/503) are logged once per host and status, naming the server only as Cloudflare or not (the header is the site's free text), recording whether a clearance was carried.
- The default user agent is Mihon's, which extensions are written and tested against. The Application handed to extensions is the real one except for preferences.

## Consequences

Extension bursts share the pool's idle limit with the app's own hosts. Cookie isolation between extension sources and the app is not a security boundary. A challenged API or image host is attributed to the source that called it.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionHost.kt`: `ExtensionHost`, `extensionClient`, `DEFAULT_USER_AGENT`, `clearsChallenge`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionLoader.kt`: `installingHost`
- `media-kit/src/main/kotlin/com/theoriacodex/app/network/AppHttpClients.kt`: `extensions`
- `media-kit/src/main/kotlin/com/theoriacodex/app/network/ConnectionMemory.kt`: `withoutRecentHosts`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/NetworkUsage.kt`: `EXTENSION`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/NetworkHelper.kt`: `NetworkHelper`
- `extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/interceptor/CloudflareInterceptor.kt`: `CloudflareInterceptor`, `reportRefusal`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionClientTest.kt`: `extension requests use the base's connection pool, traffic counting, connection events and address lookup (ADR 0057)`, `extension requests keep their own queue, timeouts and Mihon's interceptors with the rate-limit refusal, whatever the base has (ADR 0057)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/network/AppHttpClientsDerivationTest.kt`: `extension requests share the pool and teach IPv6 health, but their hosts are never warmed up (ADR 0057, 0102)`
- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionHostTest.kt`: `extensions get the app's own application and context, except that every preferences name is a no-backup file of the host's (ADR 0057, 0061)`, `extensions are handed the extension client, with Mihon's interceptors and timeouts, the browser's cookies for every host and its DNS (ADR 0056, 0057)`
- `extension-host/src/test/kotlin/eu/kanade/tachiyomi/network/interceptor/HostInterceptorsTest.kt`: `a challenge no hidden pass clears is recorded with the agent it refused, and never reaches the extension (ADR 0050, 0057)`, `a challenge another client recorded without the refused request gains the extension's, keeping its expiry (ADR 0050, 0057)`, `a challenged host that answers successfully again stops needing verification, and only that host (ADR 0050, 0057)`, `a refusal without a challenge reaches the extension and is logged once per host and status, without the server's text (ADR 0057)`
- Left to prose: that OkHttp matches pooled connections on DNS is its own rule, read in 5.5.1; whether a clearance cookie still holds once `ConnectionMemory` rules IPv6 out on a network where the WebView uses it shows only on a device; the default user agent being the one Mihon's extensions are tested against is a value chosen by observation (the tests check that a request's own agent wins and the default fills in, not which browser it names); the check page passing a standing challenge with the recorded agent is app behaviour; cookie isolation not being a security boundary is a consequence, not a rule.
