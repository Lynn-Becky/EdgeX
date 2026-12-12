package io.github.soclear.edgex.hook

import java.net.URI

/** Rewrites an omnibox-generated Bing search, never a clicked or explicitly typed URL. */
internal fun internationalBingSearchUrl(url: String, transition: Int): String? {
    // Edge Android 158 can generate a Bing search with FROM_ADDRESS_BAR alone.
    // Only accept that exact value; other LINK transitions remain untouched.
    if (transition == 0x02000000) return normalizeCnBingSearch(url)

    // Chromium PageTransition core mask; other bits are qualifiers.
    when (transition and 0xff) {
        5, 9, 10 -> return normalizeCnBingSearch(url) // GENERATED / KEYWORD / KEYWORD_GENERATED
        else -> return null
    }
}

internal fun normalizeCnBingSearch(url: String): String? =
    bingSearchWithHost(url, "cn.bing.com", "www.bing.com")

internal fun isWwwBingSearch(url: String): Boolean =
    bingSearchWithHost(url, "www.bing.com", "www.bing.com") != null

/** The outgoing URL must differ from this navigation's original URL only by host. */
internal fun shouldRestoreOriginalBingSearch(original: String, outgoing: String): Boolean =
    isWwwBingSearch(original) && normalizeCnBingSearch(outgoing) == original

private fun bingSearchWithHost(url: String, expectedHost: String, replacementHost: String): String? {
    val uri = try {
        URI(url)
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    if (!"https".equals(uri.scheme, ignoreCase = true) ||
        !expectedHost.equals(uri.rawAuthority, ignoreCase = true) ||
        uri.rawPath != "/search" ||
        uri.rawQuery?.split('&')?.any { it.startsWith("q=") && it.length > 2 } != true
    ) return null

    // Splice only the host; don't decode or re-encode the query or fragment.
    val hostOffset = uri.scheme.length + 3
    return url.replaceRange(hostOffset, hostOffset + uri.rawAuthority.length, replacementHost)
}

